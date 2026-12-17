// End-to-end tests of the HTTP API. No real OpenAI calls: one suite uses the
// mock provider, the other points the real OpenAI SDK at a local fake server
// to check the exact request we send and how we read the answer.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import http from 'node:http';
import { after, before, describe, test } from 'node:test';
import { startServer } from '../src/server.js';
import { CATEGORIES } from '../src/taxonomy.js';

const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.alloc(200, 7)]);
const hashOf = (s) => createHash('sha256').update(s).digest('hex');

function testConfig(overrides = {}) {
  return {
    host: '127.0.0.1',
    port: 0,
    dbPath: ':memory:',
    mongo: { url: undefined, dbName: undefined, dnsServers: [] },
    provider: 'mock',
    openai: {
      apiKey: 'sk-test', baseURL: undefined, model: 'gpt-6-luna', reasoningEffort: 'low',
      imageDetail: 'low', timeoutMs: 5000, maxRetries: 0, maxOutputTokens: 2000,
    },
    price: { inputPerM: 0.10, cachedInputPerM: 0.01, outputPerM: 0.50 },
    concurrency: 4,
    maxBatch: 50,
    maxThumbBytes: 1_500_000,
    ...overrides,
  };
}

async function boot(config) {
  const { server, db } = await startServer(config, { log: () => {} });
  const base = `http://127.0.0.1:${server.address().port}`;
  const api = async (method, path, { token, json, body, headers = {} } = {}) => {
    const h = { ...headers };
    if (token) h.authorization = `Bearer ${token}`;
    if (json !== undefined) h['content-type'] = 'application/json';
    const res = await fetch(base + path, { method, headers: h, body: json !== undefined ? JSON.stringify(json) : body });
    return { status: res.status, body: await res.json() };
  };
  const reg = await api('POST', '/v1/devices/register', { json: { name: 'test phone' } });
  assert.equal(reg.status, 200);
  return { server, db, api, token: reg.body.token };
}

// The API suite runs on SQLite always, and on MongoDB when MONGO_TEST=1: then it
// uses a throwaway database (sift_test_<random>) on MONGO_DB_URL and drops it at the end.
const stores = [{ name: 'sqlite', config: () => testConfig() }];
if (process.env.MONGO_TEST === '1') {
  process.loadEnvFile(new URL('../.env', import.meta.url));
  const dbName = `sift_test_${Date.now().toString(36)}`;
  stores.push({
    name: `mongo (${dbName})`,
    config: () => testConfig({ mongo: { url: process.env.MONGO_DB_URL, dbName, dnsServers: [] } }),
  });
}

function classifyForm(entries) {
  const fd = new FormData();
  fd.set('items', JSON.stringify(entries.map((e) => e.item)));
  for (const e of entries) fd.set(e.item.hash, new Blob([e.bytes], { type: 'image/jpeg' }), `${e.item.hash}.jpg`);
  return fd;
}

for (const store of stores) describe(`API with mock provider, ${store.name} store`, () => {
  let ctx;
  before(async () => { ctx = await boot(store.config()); });
  after(async () => {
    if (ctx.db.kind === 'mongo') await ctx.db.dropDatabase();
    await new Promise((r) => ctx.server.close(r));
  });

  test('health is public', async () => {
    const r = await ctx.api('GET', '/health');
    assert.equal(r.status, 200);
    assert.equal(r.body.provider, 'mock');
    assert.equal(r.body.store, ctx.db.kind);
    assert.deepEqual(r.body.categories, CATEGORIES);
  });

  test('register needs no code; missing or unknown token is refused', async () => {
    const reg = await ctx.api('POST', '/v1/devices/register', { json: {} });
    assert.equal(reg.status, 200);
    assert.ok(reg.body.token && reg.body.device_id);
    assert.equal((await ctx.api('POST', '/v1/lookup', { json: { hashes: [] } })).status, 401);
    assert.equal((await ctx.api('POST', '/v1/lookup', { token: 'bogus', json: { hashes: [] } })).status, 401);
  });

  test('lookup -> classify -> lookup, cached the second time', async () => {
    const a = hashOf('a');
    const b = hashOf('b');
    let r = await ctx.api('POST', '/v1/lookup', { token: ctx.token, json: { hashes: [a, b, a] } });
    assert.equal(r.status, 200);
    assert.deepEqual(r.body, { known: {}, unknown: [a, b] });

    const entries = [
      { item: { hash: a, bucket: 'WhatsApp Images', rel_path: 'Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/', size: 1, width: 1080, height: 1080 }, bytes: JPEG },
      { item: { hash: b, bucket: 'Screenshots', rel_path: 'Pictures/Screenshots/', size: 1, width: 1080, height: 2400 }, bytes: JPEG },
    ];
    r = await ctx.api('POST', '/v1/classify', { token: ctx.token, body: classifyForm(entries) });
    assert.equal(r.status, 200);
    assert.equal(r.body.errors.length, 0);
    const byHash = Object.fromEntries(r.body.results.map((x) => [x.hash, x]));
    assert.equal(byHash[a].top, 'meme_forward');
    assert.equal(byHash[b].top, 'screenshot');
    assert.equal(byHash[a].cached, false);
    assert.deepEqual(Object.keys(byHash[a].labels), CATEGORIES);

    r = await ctx.api('POST', '/v1/classify', { token: ctx.token, body: classifyForm(entries) });
    assert.ok(r.body.results.every((x) => x.cached), 'second classify must come from the cache');

    const stats = await ctx.api('GET', '/v1/stats', { token: ctx.token });
    assert.equal(stats.body.by_model[0].calls, 2, 'the model ran once per image, not twice');

    r = await ctx.api('POST', '/v1/lookup', { token: ctx.token, json: { hashes: [a, b, hashOf('c')] } });
    assert.deepEqual(Object.keys(r.body.known).sort(), [a, b].sort());
    assert.deepEqual(r.body.unknown, [hashOf('c')]);
  });

  test('accepts the hand-built multipart body the Android app sends', async () => {
    const h = hashOf('android');
    const boundary = '----sift123456';
    const items = JSON.stringify([{ hash: h, bucket: 'Camera', rel_path: 'DCIM/Camera/', size: 5, width: 4000, height: 3000 }]);
    const body = Buffer.concat([
      Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="items"\r\n\r\n${items}\r\n`),
      Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${h}"; filename="${h}.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`),
      JPEG,
      Buffer.from(`\r\n--${boundary}--\r\n`),
    ]);
    const r = await ctx.api('POST', '/v1/classify', {
      token: ctx.token, body, headers: { 'content-type': `multipart/form-data; boundary=${boundary}` },
    });
    assert.equal(r.status, 200, JSON.stringify(r.body));
    assert.equal(r.body.results[0].top, 'person_photo');
  });

  test('rejects bad items and non-image thumbnails', async () => {
    const fd = new FormData();
    fd.set('items', JSON.stringify([{ hash: 'NOT-A-HASH' }]));
    assert.equal((await ctx.api('POST', '/v1/classify', { token: ctx.token, body: fd })).status, 400);

    const h = hashOf('text-file');
    const r = await ctx.api('POST', '/v1/classify', {
      token: ctx.token, body: classifyForm([{ item: { hash: h }, bytes: Buffer.from('hello') }]),
    });
    assert.equal(r.status, 200);
    assert.equal(r.body.results.length, 0);
    assert.equal(r.body.errors[0].retryable, false);
  });

  test('labels sync returns everything after a timestamp', async () => {
    const r = await ctx.api('GET', '/v1/labels?since=0', { token: ctx.token });
    assert.equal(r.status, 200);
    assert.ok(r.body.labels.length >= 3);
    const later = await ctx.api('GET', `/v1/labels?since=${r.body.next_since}`, { token: ctx.token });
    assert.equal(later.body.labels.length, 0);
  });

  test('rules are validated and stored per device', async () => {
    assert.deepEqual((await ctx.api('GET', '/v1/rules', { token: ctx.token })).body, []);
    const bad = await ctx.api('PUT', '/v1/rules', { token: ctx.token, json: [{ category: 'cats', action: 'trash', min_conf: 0.9 }] });
    assert.equal(bad.status, 400);
    const low = await ctx.api('PUT', '/v1/rules', { token: ctx.token, json: [{ category: 'meme_forward', action: 'trash', min_conf: 0.2 }] });
    assert.equal(low.status, 400);
    const rules = [
      { category: 'wishes_greeting', action: 'trash', min_conf: 0.9, schedule: { time: '02:00', every_days: 3 } },
      { category: 'god_religious', action: 'trash', min_conf: 0.85 },
    ];
    assert.equal((await ctx.api('PUT', '/v1/rules', { token: ctx.token, json: rules })).status, 200);
    assert.deepEqual((await ctx.api('GET', '/v1/rules', { token: ctx.token })).body, rules);
  });
});

// The endpoints behind the app's Home, Trash and Settings screens.
for (const store of stores) describe(`App screens API, ${store.name} store`, () => {
  let ctx;
  let token;
  const installId = `test-install-${Date.now().toString(36)}`;
  const scores = (over) => ({ ...Object.fromEntries(CATEGORIES.map((c) => [c, 0.02])), ...over });
  const h = { wish: hashOf('s-wish'), family: hashOf('s-family'), shot: hashOf('s-shot'), none: hashOf('s-none') };

  before(async () => {
    ctx = await boot(store.config());
    const save = (hash, labels, text = '') => ctx.db.saveLabel({
      hash, labels, top: 'other', caption: `caption ${hash.slice(0, 4)}`, text, model: 'test', provider: 'test', deviceId: null, bucket: null,
    });
    await save(h.wish, scores({ wishes_greeting: 0.95 }));
    await save(h.family, scores({ wishes_greeting: 0.95, person_photo: 0.6 }));
    await save(h.shot, scores({ screenshot: 0.92 }), 'Hello Payment Done');
    // High on two kinds: counted once, under its main kind (meme 0.97 beats wishes 0.93).
    await save(h.none, scores({ wishes_greeting: 0.93, meme_forward: 0.97 }));
  });
  after(async () => {
    if (ctx.db.kind === 'mongo') await ctx.db.dropDatabase();
    await new Promise((r) => ctx.server.close(r));
  });

  test('install_id gives a reinstalled app its device back with a new token', async () => {
    const first = await ctx.api('POST', '/v1/devices/register', { json: { name: 'p', install_id: installId } });
    assert.equal(first.status, 200);
    assert.equal(first.body.restored, false);
    const again = await ctx.api('POST', '/v1/devices/register', { json: { name: 'p', install_id: installId } });
    assert.equal(again.body.device_id, first.body.device_id);
    assert.equal(again.body.restored, true);
    assert.equal((await ctx.api('GET', '/v1/settings', { token: first.body.token })).status, 401, 'old token stops working');
    token = again.body.token;
    assert.equal((await ctx.api('GET', '/v1/settings', { token })).status, 200);
    assert.equal((await ctx.api('POST', '/v1/devices/register', { json: { install_id: 'bad id!' } })).status, 400);
  });

  test('settings: defaults, validation, stored per device, rules follow', async () => {
    const d = await ctx.api('GET', '/v1/settings', { token });
    assert.deepEqual(d.body.kinds, ['wishes_greeting', 'god_religious']);
    assert.equal(d.body.test_mode, true);
    assert.equal(d.body.updated_at, 0);
    assert.equal((await ctx.api('PUT', '/v1/settings', { token, json: { kinds: ['cats'] } })).status, 400);
    assert.equal((await ctx.api('PUT', '/v1/settings', { token, json: { min_conf: 0.5 } })).status, 400);
    assert.equal((await ctx.api('PUT', '/v1/settings', { token, json: { schedule: { freq: 'custom' } } })).status, 400);
    const put = await ctx.api('PUT', '/v1/settings', {
      token, json: { kinds: ['screenshot', 'wishes_greeting'], min_conf: 0.9, schedule: { freq: 'every_3_days', time: '02:00' } },
    });
    assert.equal(put.status, 200, JSON.stringify(put.body));
    assert.deepEqual(put.body.kinds, ['wishes_greeting', 'screenshot'], 'kinds come back in screen order');
    assert.equal(put.body.schedule.repeat_days, 3);
    assert.equal(put.body.test_mode, true, 'fields not sent are kept');
    assert.ok(put.body.updated_at > 0);
    assert.deepEqual((await ctx.api('GET', '/v1/settings', { token })).body, put.body);
    const rules = (await ctx.api('GET', '/v1/rules', { token })).body;
    assert.deepEqual(rules.map((r) => r.category), ['wishes_greeting', 'screenshot']);
    // Back to wishes only for the next tests.
    await ctx.api('PUT', '/v1/settings', { token, json: { kinds: ['wishes_greeting'] } });
  });

  test('inventory in parts, then summary counts like the Home screen', async () => {
    let r = await ctx.api('POST', '/v1/inventory', { token, json: { sync_id: 'scan01', hashes: [h.wish, h.family] } });
    assert.equal(r.status, 200);
    r = await ctx.api('POST', '/v1/inventory', { token, json: { sync_id: 'scan01', hashes: [h.shot, h.none], done: true } });
    assert.equal(r.body.total, 4);
    const s = (await ctx.api('GET', '/v1/summary', { token })).body;
    assert.equal(s.gallery, 4);
    assert.equal(s.labeled, 4);
    assert.equal(s.not_labeled, 0);
    assert.equal(s.with_text, 1);
    assert.equal(s.ready_to_clean, 1, 'only the wish card: the family photo is protected, the meme is a meme');
    assert.deepEqual(s.ready_by_kind, { wishes_greeting: 1 });
    assert.equal(s.by_kind.person_photo.photos, 1);
    assert.equal(s.by_kind.screenshot.would_clean, 1, 'switching screenshots on would clean 1');
    assert.equal(s.by_kind.wishes_greeting.would_clean, 1, 'the meme is not counted under wishes too');
    assert.equal(s.by_kind.meme_forward.would_clean, 1);
    const onSum = Object.entries(s.by_kind).filter(([k]) => ['wishes_greeting'].includes(k)).reduce((a, [, v]) => a + v.would_clean, 0);
    assert.equal(onSum, s.ready_to_clean, 'counts of switched-on kinds add up to ready to clean');

    // A new scan replaces the list: photos gone from the phone drop out.
    r = await ctx.api('POST', '/v1/inventory', { token, json: { sync_id: 'scan02', hashes: [h.wish, h.shot], done: true } });
    assert.equal(r.body.removed, 2);
    assert.equal((await ctx.api('GET', '/v1/summary', { token })).body.gallery, 2);
    assert.equal((await ctx.api('POST', '/v1/inventory', { token, json: { sync_id: 'x', hashes: [] } })).status, 400);
  });

  test('photo list: filter by kind, search the text in the photo, CSV', async () => {
    let r = await ctx.api('GET', '/v1/photos?q=payment', { token });
    assert.equal(r.body.total, 1);
    assert.equal(r.body.photos[0].hash, h.shot);
    assert.equal(r.body.photos[0].kind, 'screenshot');
    r = await ctx.api('GET', '/v1/photos?ready=1', { token });
    assert.deepEqual(r.body.photos.map((p) => p.hash), [h.wish]);
    assert.equal((await ctx.api('GET', '/v1/photos?kind=cats', { token })).status, 400);
    const csv = await fetch(`http://127.0.0.1:${ctx.server.address().port}/v1/photos?format=csv`, { headers: { authorization: `Bearer ${token}` } });
    assert.match(csv.headers.get('content-type'), /text\/csv/);
    const text = await csv.text();
    assert.match(text, /hash,kind,confidence,protected,caption,text_in_image/);
    assert.match(text, /Hello Payment Done/);
  });

  test('history: events are stored, restored photos stop counting as ready', async () => {
    assert.equal((await ctx.api('POST', '/v1/events', { token, json: { type: 'nuke' } })).status, 400);
    let r = await ctx.api('POST', '/v1/events', {
      token,
      json: {
        events: [
          { type: 'trash', count: 3, bytes: 3_000_000, kinds: { wishes_greeting: 3 } },
          { type: 'restore', count: 1, hashes: [h.wish] },
          { type: 'trash_deleted', count: 2, bytes: 2_000_000 },
        ],
      },
    });
    assert.equal(r.status, 200, JSON.stringify(r.body));
    const hist = (await ctx.api('GET', '/v1/history?days=7', { token })).body;
    assert.equal(hist.events.length, 3);
    assert.deepEqual(hist.totals, { trashed: 3, restored: 1, deleted_forever: 2, bytes_freed: 2_000_000, clean_runs: 0 });
    const s = (await ctx.api('GET', '/v1/summary', { token })).body;
    assert.equal(s.ready_to_clean, 0, 'the restored wish card is kept');
    assert.equal(s.kept, 1);
  });
});

describe('OpenAI provider against a fake OpenAI server', () => {
  let ctx;
  let fake;
  const seen = [];
  let mode = 'ok';

  before(async () => {
    fake = http.createServer(async (req, res) => {
      const chunks = [];
      for await (const c of req) chunks.push(c);
      const body = JSON.parse(Buffer.concat(chunks).toString());
      seen.push({ path: req.url, auth: req.headers.authorization, body });
      const reply = (status, obj) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(obj)); };
      if (mode === 'unauthorized') return reply(401, { error: { message: 'Incorrect API key provided', type: 'invalid_request_error' } });
      const labels = Object.fromEntries(CATEGORIES.map((c) => [c, 0.02]));
      labels.wishes_greeting = 0.97;
      labels.god_religious = 1.4; // out of range on purpose: must be clamped to 1
      const content = mode === 'refusal'
        ? [{ type: 'refusal', refusal: 'I cannot help with that.' }]
        : [{ type: 'output_text', annotations: [], text: JSON.stringify({ caption: 'Good morning card with Ganesha', text: 'शुभ प्रभात\n  Good   Morning', labels, top: 'wishes_greeting' }) }];
      reply(200, {
        id: 'resp_1', object: 'response', created_at: 0, status: 'completed', model: 'gpt-6-luna',
        output: [
          { type: 'reasoning', id: 'rs_1', summary: [] },
          { type: 'message', id: 'msg_0', role: 'assistant', status: 'completed', phase: 'commentary', content: [{ type: 'output_text', annotations: [], text: 'Looking at the image.' }] },
          { type: 'message', id: 'msg_1', role: 'assistant', status: 'completed', phase: 'final_answer', content },
        ],
        usage: {
          input_tokens: 1000, input_tokens_details: { cached_tokens: 200, cache_write_tokens: 0 },
          output_tokens: 100, output_tokens_details: { reasoning_tokens: 40 }, total_tokens: 1100,
        },
      });
    });
    await new Promise((r) => fake.listen(0, '127.0.0.1', r));
    const cfg = testConfig({ provider: 'openai', concurrency: 1 });
    cfg.openai.baseURL = `http://127.0.0.1:${fake.address().port}/v1`;
    ctx = await boot(cfg);
  });
  after(() => { ctx.server.close(); fake.close(); });

  test('sends image + JSON schema and stores clamped labels with cost', async () => {
    const h = hashOf('luna');
    const r = await ctx.api('POST', '/v1/classify', {
      token: ctx.token,
      body: classifyForm([{ item: { hash: h, bucket: 'WhatsApp Images', rel_path: 'WhatsApp/Media/WhatsApp Images/', width: 720, height: 720 }, bytes: JPEG }]),
    });
    assert.equal(r.status, 200, JSON.stringify(r.body));
    assert.equal(r.body.errors.length, 0, JSON.stringify(r.body.errors));
    const res = r.body.results[0];
    assert.equal(res.top, 'wishes_greeting');
    assert.equal(res.labels.god_religious, 1);
    assert.equal(res.caption, 'Good morning card with Ganesha');
    assert.equal(res.text, 'शुभ प्रभात Good Morning', 'OCR text is kept, whitespace collapsed');
    assert.equal(res.model, 'gpt-6-luna');
    const looked = await ctx.api('POST', '/v1/lookup', { token: ctx.token, json: { hashes: [h] } });
    assert.equal(looked.body.known[h].text, 'शुभ प्रभात Good Morning', 'lookup returns the stored OCR text');

    const sent = seen.at(-1);
    assert.equal(sent.path, '/v1/responses');
    assert.equal(sent.auth, 'Bearer sk-test');
    assert.equal(sent.body.model, 'gpt-6-luna');
    assert.equal(sent.body.store, false);
    assert.deepEqual(sent.body.reasoning, { effort: 'low' });
    assert.match(sent.body.instructions, /wishes_greeting/);
    const [textPart, imagePart] = sent.body.input[0].content;
    assert.equal(textPart.type, 'input_text');
    assert.match(textPart.text, /WhatsApp Images/);
    assert.equal(imagePart.type, 'input_image');
    assert.equal(imagePart.detail, 'low');
    assert.equal(imagePart.image_url, `data:image/jpeg;base64,${JPEG.toString('base64')}`);
    assert.equal(sent.body.text.format.type, 'json_schema');
    assert.equal(sent.body.text.format.strict, true);
    assert.deepEqual(sent.body.text.format.schema.properties.labels.required, CATEGORIES);

    const stats = (await ctx.api('GET', '/v1/stats', { token: ctx.token })).body;
    // (800 fresh * 0.10 + 200 cached * 0.01 + 100 out * 0.50) / 1e6
    assert.equal(stats.total_cost_usd, 0.000132);
  });

  test('a refusal is reported as a retryable error, not a label', async () => {
    mode = 'refusal';
    const r = await ctx.api('POST', '/v1/classify', {
      token: ctx.token, body: classifyForm([{ item: { hash: hashOf('refuse') }, bytes: JPEG }]),
    });
    assert.equal(r.body.results.length, 0);
    assert.match(r.body.errors[0].error, /refused/);
    assert.equal(r.body.errors[0].retryable, true);
  });

  test('a bad API key stops the batch instead of failing every image slowly', async () => {
    mode = 'unauthorized';
    const before = seen.length;
    const entries = ['x1', 'x2', 'x3'].map((s) => ({ item: { hash: hashOf(s) }, bytes: JPEG }));
    const r = await ctx.api('POST', '/v1/classify', { token: ctx.token, body: classifyForm(entries) });
    assert.equal(r.body.results.length, 0);
    assert.equal(r.body.errors.length, 3);
    assert.ok(r.body.errors.every((e) => e.retryable === false && e.fatal === true));
    assert.equal(seen.length - before, 1, 'only one call reached OpenAI');
  });
});
