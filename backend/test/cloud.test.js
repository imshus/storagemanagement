// "Move to cloud". The phone deletes its own copy when the server says "done", so most of
// these tests are about never saying that for a file that is not there, whole and correct.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { fakeS3 } from '../scripts/fake-s3.js';
import { createCloud, diskFull } from '../src/cloud.js';
import { createCrypt } from '../src/crypt.js';
import { startServer } from '../src/server.js';

const sha = (b) => createHash('sha256').update(b).digest('hex');
const CHUNK = 1000; // not a multiple of 16, the block size of the encryption
const KEY = 'ab'.repeat(32);

function testConfig(dir, cloud = {}) {
  return {
    host: '127.0.0.1', port: 0, dbPath: ':memory:', mongo: { url: undefined, dbName: undefined, dnsServers: [] }, provider: 'mock',
    openai: {}, price: { inputPerM: 0, cachedInputPerM: 0, outputPerM: 0 }, concurrency: 1, maxBatch: 50, maxThumbBytes: 1_000_000,
    cloud: { dir, key: KEY, quotaBytes: 20_000, totalBytes: 60_000, minFreeBytes: 0, maxFileBytes: 15_000, chunkBytes: CHUNK, ...cloud },
  };
}

async function boot(config) {
  const lines = [];
  const { server, db, cloudStarted } = await startServer(config, { log: (l) => lines.push(l) });
  await cloudStarted;
  const base = `http://127.0.0.1:${server.address().port}`;
  const raw = (method, p, { token, json, body, headers = {} } = {}) => fetch(base + p, {
    method, headers: { ...headers, ...(token ? { authorization: `Bearer ${token}` } : {}), ...(json ? { 'content-type': 'application/json' } : {}) }, body: json ? JSON.stringify(json) : body,
  });
  const api = async (...a) => { const r = await raw(...a); return { status: r.status, body: await r.json() }; };
  const phone = async (install_id) => (await api('POST', '/v1/devices/register', { json: { name: 'phone', ...(install_id ? { install_id } : {}) } })).body.token;
  const join = async (email, password = 'correct horse') => { const token = await phone(); const r = await api('POST', '/v1/cloud/account', { token, json: { email, password } }); assert.equal(r.status, 200, JSON.stringify(r.body)); return { token, code: r.body.recovery_code }; };
  const begin = (token, buf, more = {}) => api('POST', '/v1/cloud/files', { token, json: { sha256: sha(buf), size: buf.length, name: 'a.jpg', path: 'DCIM/a.jpg', kind: 'photo', taken_at: 5, ...more } });
  const put = (token, id, offset, buf) => api('PUT', `/v1/cloud/files/${id}?offset=${offset}`, { token, body: buf });
  const finish = (token, id) => api('POST', `/v1/cloud/files/${id}/finish`, { token });
  const upload = async (token, buf, more) => {
    const b = await begin(token, buf, more);
    assert.equal(b.status, 200, JSON.stringify(b.body));
    for (let at = b.body.offset; at < buf.length; at += CHUNK) assert.equal((await put(token, b.body.id, at, buf.subarray(at, at + CHUNK))).status, 200);
    return { id: b.body.id, end: await finish(token, b.body.id) };
  };
  const close = () => new Promise((r) => { server.close(r); server.closeAllConnections(); });
  return { server, db, api, raw, phone, join, begin, put, finish, upload, lines, close };
}

const stores = [{ name: 'sqlite, folder' }, { name: 'sqlite, S3', s3: true }];
if (process.env.MONGO_TEST === '1') {
  process.loadEnvFile(new URL('../.env', import.meta.url));
  stores.push({ name: 'mongo, S3', s3: true, mongo: { url: process.env.MONGO_DB_URL, dbName: `sift_test_c${Date.now().toString(36)}`, dnsServers: [] } });
}

// Side by side: most of the time goes into password hashes, which are slow on purpose.
describe('cloud', { concurrency: true }, () => { for (const store of stores) describe(store.name, { concurrency: false }, () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'sift-cloud-'));
  let x, s3, config;
  before(async () => {
    config = testConfig(dir);
    if (store.mongo) config.mongo = store.mongo;
    if (store.s3) { s3 = await fakeS3(); config.cloud.s3 = s3.settings; }
    x = await boot(config);
  });
  after(async () => {
    if (x.db.kind === 'mongo') await x.db.dropDatabase();
    await x.close();
    await s3?.close();
    rmSync(dir, { recursive: true, force: true });
  });
  const onDisk = () => (existsSync(dir) ? readdirSync(dir, { recursive: true }).map(String).filter((f) => /\.(bin|part|jpg)$/.test(f)) : []);
  /** Everything kept anywhere: in the bucket and in the folder. */
  const kept = () => [...onDisk(), ...(s3 ? s3.objects.keys() : [])];
  const find = (list, id, ext) => list.find((f) => f.endsWith(`${id}.${ext}`)) ?? 'none';
  const read = (id, ext = 'bin') => (s3 && ext !== 'part' ? s3.objects.get(find([...s3.objects.keys()], id, ext)).body : readFileSync(path.join(dir, find(onDisk(), id, ext))));
  const change = (id, body) => (s3 ? s3.put(find([...s3.objects.keys()], id, 'bin'), body) : writeFileSync(path.join(dir, find(onDisk(), id, 'bin')), body));
  const lose = (id) => (s3 ? s3.objects.delete(find([...s3.objects.keys()], id, 'bin')) : rmSync(path.join(dir, find(onDisk(), id, 'bin'))));

  test('needs a phone token and a sign-in', async () => {
    assert.equal((await x.api('GET', '/v1/cloud')).status, 401);
    const token = await x.phone();
    const s = await x.api('GET', '/v1/cloud', { token });
    assert.equal(s.body.signed_in, false);
    assert.equal(s.body.chunk_bytes, CHUNK);
    assert.equal((await x.begin(token, Buffer.from('x'))).status, 403);
    assert.equal((await x.api('GET', '/v1/cloud/files', { token })).status, 403);
    const h = (await x.api('GET', '/health')).body.cloud;
    assert.deepEqual([h.on, h.storage], [true, s3 ? 's3' : 'disk']);
  });

  test('a file arrives in parts, is checked, listed and comes back the same', async () => {
    const { token } = await x.join('parts@example.com');
    const buf = randomBytes(3500);
    const { id, end } = await x.upload(token, buf);
    assert.deepEqual(end.body, { id, done: true, sha256: sha(buf), size: 3500 });
    const l = (await x.api('GET', '/v1/cloud/files', { token })).body;
    assert.equal(l.files.length, 1);
    assert.equal(l.files[0].name, 'a.jpg');
    assert.equal(l.files[0].path, 'DCIM/a.jpg');
    assert.equal(l.files[0].taken_at, 5);
    assert.equal(l.next, null);
    const back = await x.raw('GET', `/v1/cloud/files/${id}`, { token });
    assert.deepEqual(Buffer.from(await back.arrayBuffer()), buf);
    const rest = await x.raw('GET', `/v1/cloud/files/${id}`, { token, headers: { range: 'bytes=3000-' } });
    assert.equal(rest.status, 206);
    assert.equal(rest.headers.get('content-range'), 'bytes 3000-3499/3500');
    assert.deepEqual(Buffer.from(await rest.arrayBuffer()), buf.subarray(3000));
    const s = (await x.api('GET', '/v1/cloud', { token })).body;
    assert.deepEqual([s.files, s.used_bytes, s.quota_bytes, s.email], [1, 3500, 20_000, 'parts@example.com']);
  });

  test('never "done" while bytes are missing or wrong', async () => {
    const { token } = await x.join('wrong@example.com');
    const buf = randomBytes(1500);
    const { body: { id } } = await x.begin(token, buf);
    assert.equal((await x.finish(token, id)).status, 409, 'nothing sent yet');
    await x.put(token, id, 0, buf.subarray(0, 1000));
    const early = await x.finish(token, id);
    assert.deepEqual([early.status, early.body.offset, early.body.done], [409, 1000, undefined]);
    const bad = Buffer.from(buf.subarray(1000)); bad[7] ^= 1;
    await x.put(token, id, 1000, bad);
    const damaged = await x.finish(token, id);
    assert.deepEqual([damaged.status, damaged.body.offset], [422, 0]);
    assert.equal((await x.api('GET', '/v1/cloud/files', { token })).body.files.length, 0);
    assert.equal((await x.raw('GET', `/v1/cloud/files/${id}`, { token })).status, 404, 'an unfinished file cannot be read');
    assert.equal((await x.upload(token, buf)).end.body.done, true, 'the second try works');
  });

  test('an upload goes on where it stopped; a part sent twice or out of place is refused', async () => {
    const { token } = await x.join('resume@example.com');
    const buf = randomBytes(2500);
    const { body: { id } } = await x.begin(token, buf);
    await x.put(token, id, 0, buf.subarray(0, 1000));
    const again = await x.put(token, id, 0, buf.subarray(0, 1000));
    assert.deepEqual([again.status, again.body.offset], [409, 1000]);
    assert.deepEqual((await x.put(token, id, 2000, buf.subarray(2000))).body.offset, 1000);
    const b = await x.begin(token, buf);
    assert.deepEqual([b.body.id, b.body.offset, b.body.done], [id, 1000, false]);
    assert.equal((await x.put(token, id, 1000, randomBytes(CHUNK + 1))).status, 413, 'part too large');
    await x.put(token, id, 1000, buf.subarray(1000, 2000));
    assert.equal((await x.put(token, id, 2000, randomBytes(600))).status, 400, 'more than the file has');
    // The same part twice at once: one is taken, the other is told to go on.
    const both = await Promise.all([1, 2].map(() => x.put(token, id, 2000, buf.subarray(2000))));
    assert.deepEqual(both.map((r) => r.status).sort(), [200, 409]);
    assert.equal((await x.finish(token, id)).body.done, true);
    assert.equal((await x.finish(token, id)).body.done, true, 'asking again is fine');
  });

  test('a file that was stored before is read again, not just believed', async () => {
    const { token } = await x.join('twice@example.com');
    const buf = randomBytes(1200);
    const { id } = await x.upload(token, buf);
    const b = await x.begin(token, buf);
    assert.deepEqual([b.body.done, b.body.offset], [true, 1200]);
    assert.equal((await x.finish(token, id)).body.done, true);

    const hurt = Buffer.from(read(id)); hurt[3] ^= 1;
    change(id, hurt);
    assert.equal((await x.finish(token, id)).status, 422, 'damaged where it is stored');
    assert.equal((await x.upload(token, buf)).end.body.done, true);

    lose(id);
    assert.equal((await x.finish(token, id)).status, 422, 'gone from where it was stored');
    const c = await x.begin(token, buf);
    assert.deepEqual([c.body.done, c.body.offset], [false, 0]);
    assert.equal((await x.upload(token, buf)).end.body.done, true);
    assert.deepEqual(Buffer.from(await (await x.raw('GET', `/v1/cloud/files/${id}`, { token })).arrayBuffer()), buf);
  });

  test('everything that is stored is encrypted: file, parts, small picture, name and folder', async () => {
    const { token } = await x.join('hidden@example.com');
    const buf = Buffer.from('my private words '.repeat(150));
    const more = { name: 'salary-slip.pdf', path: 'Documents/Office/salary-slip.pdf' };
    const { body: { id } } = await x.begin(token, buf, more);
    await x.put(token, id, 0, buf.subarray(0, 1000));
    const clear = (b) => /private|words|salary|Office/.test(Buffer.from(b).toString('latin1'));
    assert.equal(read(id, 'part').length, 1000);
    assert.ok(!clear(read(id, 'part')), 'also while it is still arriving');
    await x.upload(token, buf, more);
    assert.equal(read(id).length, buf.length);
    assert.ok(!clear(read(id)));
    const jpg = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.from('private picture')]);
    await x.raw('PUT', `/v1/cloud/files/${id}/thumb`, { token, body: jpg });
    assert.ok(!clear(read(id, 'jpg')));
    assert.ok(!clear(JSON.stringify(await x.db.cloudFile(id))), 'and in the database');
    const [f] = (await x.api('GET', '/v1/cloud/files', { token })).body.files;
    assert.deepEqual([f.name, f.path], [more.name, more.path], 'its owner sees the names');
    for (const from of [1, 15, 16, 1003]) {
      const r = await x.raw('GET', `/v1/cloud/files/${id}`, { token, headers: { range: `bytes=${from}-` } });
      assert.deepEqual(Buffer.from(await r.arrayBuffer()), buf.subarray(from), `from byte ${from}`);
    }
    assert.ok(!onDisk().some((n) => n.endsWith('.part') && n.includes(id)), 'the collected parts are gone');
  });

  test('another key, or a place without the files, keeps the cloud off', async () => {
    const { token } = await x.join('keys@example.com');
    await x.upload(token, randomBytes(40));
    const start = async (cloud) => {
      const lines = [];
      const c = createCloud({ config: { ...config, cloud: { ...config.cloud, ...cloud } }, db: x.db, log: (l) => lines.push(l) });
      await c.start();
      return { info: c.info, lines };
    };
    const other = await start({ key: 'cd'.repeat(32) });
    assert.equal(other.info.on, false);
    assert.match(other.info.problem, /CLOUD_KEY is not the key/);
    assert.equal(other.lines.length, 1, 'and the log says so');
    assert.match((await start({ key: undefined })).info.problem, /CLOUD_KEY is not set/);
    assert.match((await start({ key: 'secret' })).info.problem, /64 characters/);
    const empty = mkdtempSync(path.join(tmpdir(), 'sift-empty-'));
    const s = s3 && await fakeS3();
    const moved = await start({ dir: empty, ...(s ? { s3: s.settings } : {}) });
    assert.match(moved.info.problem, /is a new one/);
    await s?.close();
    rmSync(empty, { recursive: true, force: true });
    assert.equal((await start({})).info.on, true);
  });

  if (store.s3) test('S3 has trouble: never "done", nothing is lost, and it goes on afterwards', async () => {
    const { token } = await x.join('trouble@example.com');
    const buf = randomBytes(1800);
    const during = async (fault, job) => { s3.fault = fault; try { return await job(); } finally { s3.fault = () => undefined; } };
    const { body: { id } } = await x.begin(token, buf);
    await x.put(token, id, 0, buf.subarray(0, 1000));
    await x.put(token, id, 1000, buf.subarray(1000));
    const listed = async () => (await x.api('GET', '/v1/cloud/files', { token })).body.files.length;

    for (const [name, fault] of [
      ['no right to store', (w) => (w === 'PUT' ? [403, 'AccessDenied'] : undefined)],
      ['accepts the file and does not have it', (w) => (w === 'PUT' ? 'lose' : undefined)],
      ['stores it but does not confirm', (w) => (w === 'HEAD' ? [403, 'AccessDenied'] : undefined)],
      ['the connection breaks each time', (w) => (w === 'PUT' ? 'cut' : undefined)],
    ]) {
      const r = await during(fault, () => x.finish(token, id));
      assert.deepEqual([r.status, r.body.done], [503, undefined], name);
      assert.equal(await listed(), 0, name);
    }
    let n = 0;
    const r = await during((w) => (w === 'PUT' && ++n === 1 ? 'cut' : undefined), () => x.finish(token, id));
    assert.equal(r.body.done, true, 'one break is made good, without sending the file again from the phone');
    const put = s3.seen.findLast((q) => q.what === 'PUT' && q.key.endsWith(`${id}.bin`)).headers;
    assert.deepEqual([put['x-amz-storage-class'], put['x-amz-server-side-encryption']], ['STANDARD', 'AES256']);

    const cut = await during((w) => (w === 'GET' ? 'cut' : undefined), () => x.raw('GET', `/v1/cloud/files/${id}`, { token }).then((q) => q.arrayBuffer()).catch(() => 'broken'));
    assert.equal(cut, 'broken', 'half a file does not look like a whole one');
    const rest = await x.raw('GET', `/v1/cloud/files/${id}`, { token, headers: { range: 'bytes=900-' } });
    assert.deepEqual(Buffer.from(await rest.arrayBuffer()), buf.subarray(900));

    const del = await during((w) => (w === 'DELETE' ? [403, 'AccessDenied'] : undefined), () => x.api('DELETE', `/v1/cloud/files/${id}`, { token }));
    assert.equal(del.status, 503);
    assert.equal(await listed(), 1, 'what S3 did not delete is still shown');
    const all = await during((w) => (w === 'DELETE' ? [403, 'AccessDenied'] : undefined), () => x.api('POST', '/v1/cloud/account/delete', { token, json: { password: 'correct horse' } }));
    assert.equal(all.status, 503);
    assert.equal((await x.api('GET', '/v1/cloud', { token })).body.signed_in, true, 'the account stays until its files are gone');
    assert.ok(!x.lines.join('\n').includes('secret'), 'no keys in the log');
  });

  test('nobody reaches the files of another account', async () => {
    const a = await x.join('one@example.com');
    const b = await x.join('two@example.com');
    const buf = randomBytes(900);
    const { id } = await x.upload(a.token, buf);
    for (const [m, p] of [['GET', ''], ['GET', '/thumb'], ['DELETE', ''], ['POST', '/finish'], ['PUT', '?offset=0']]) {
      assert.equal((await x.raw(m, `/v1/cloud/files/${id}${p}`, { token: b.token, body: m === 'PUT' ? 'x' : undefined })).status, 404, `${m} ${p}`);
    }
    assert.equal((await x.begin(b.token, buf)).body.done, false, 'having the hash is not having the file');
    assert.equal((await x.api('GET', '/v1/cloud/files', { token: b.token })).body.files.length, 0);
    assert.equal((await x.raw('GET', '/v1/cloud/files/..%2F..%2Fpackage.json', { token: a.token })).status, 404);
    assert.equal((await x.raw('GET', `/v1/cloud/files/${id}`, { token: a.token })).status, 200);
  });

  test('sign in on a new phone; a reinstalled app has to sign in again', async () => {
    const { token } = await x.join('Move@Example.com ');
    const { id } = await x.upload(token, randomBytes(100));
    const next = await x.phone('install-1234567890');
    assert.equal((await x.api('POST', '/v1/cloud/login', { token: next, json: { email: 'move@example.com', password: 'wrong one' } })).status, 403);
    assert.equal((await x.api('POST', '/v1/cloud/login', { token: next, json: { email: 'nobody@example.com', password: 'correct horse' } })).status, 403);
    assert.equal((await x.api('POST', '/v1/cloud/login', { token: next, json: { email: 'move@example.com', password: 'correct horse' } })).body.files, 1);
    assert.equal((await x.raw('GET', `/v1/cloud/files/${id}`, { token: next })).status, 200);
    const again = await x.phone('install-1234567890');
    assert.equal((await x.api('GET', '/v1/cloud', { token: again })).body.signed_in, false);
    assert.equal((await x.raw('GET', `/v1/cloud/files/${id}`, { token: again })).status, 403);
    await x.api('POST', '/v1/cloud/logout', { token });
    assert.equal((await x.raw('GET', `/v1/cloud/files/${id}`, { token })).status, 403);
  });

  test('weak passwords, bad emails and a taken email are refused; nothing secret is stored or logged', async () => {
    const token = await x.phone();
    const make = (email, password) => x.api('POST', '/v1/cloud/account', { token, json: { email, password } });
    assert.equal((await make('nope', 'correct horse')).status, 400);
    assert.equal((await make('weak@example.com', 'short')).status, 400);
    const r = await make('secret@example.com', 'my own password');
    assert.match(r.body.recovery_code, /^([A-HJ-NP-Z2-9]{5}-){3}[A-HJ-NP-Z2-9]{5}$/);
    assert.equal((await make('SECRET@example.com', 'another password')).status, 409);
    const a = JSON.stringify(await x.db.accountByEmail('secret@example.com'));
    assert.ok(!a.includes('my own password') && !a.includes(r.body.recovery_code));
    assert.ok(!x.lines.join('\n').match(/my own password|@example\.com/i), 'no emails or passwords in the log');
  });

  test('the recovery code sets a new password, once, and signs other phones out', async () => {
    const { token, code } = await x.join('lost@example.com');
    const next = await x.phone();
    const reset = (recovery_code) => x.api('POST', '/v1/cloud/reset', { token: next, json: { email: 'lost@example.com', password: 'brand new pass', recovery_code } });
    assert.equal((await reset('AAAAA-AAAAA-AAAAA-AAAAA')).status, 403);
    const r = await reset(code.toLowerCase().replaceAll('-', ' '));
    assert.equal(r.status, 200);
    assert.notEqual(r.body.recovery_code, code);
    assert.equal((await x.api('GET', '/v1/cloud', { token })).body.signed_in, false);
    assert.equal((await x.api('GET', '/v1/cloud', { token: next })).body.signed_in, true);
    assert.equal((await reset(code)).status, 403, 'the old code is used up');
    assert.equal((await x.api('POST', '/v1/cloud/login', { token, json: { email: 'lost@example.com', password: 'correct horse' } })).status, 403);
  });

  test('a new recovery code needs the password and replaces the old one', async () => {
    const { token, code } = await x.join('code@example.com');
    assert.equal((await x.api('POST', '/v1/cloud/account/code', { token, json: { password: 'not it' } })).status, 403);
    const r = await x.api('POST', '/v1/cloud/account/code', { token, json: { password: 'correct horse' } });
    assert.equal(r.status, 200);
    const reset = async (recovery_code) => (await x.api('POST', '/v1/cloud/reset', { token: await x.phone(), json: { email: 'code@example.com', password: 'brand new pass', recovery_code } })).status;
    assert.equal(await reset(code), 403);
    assert.equal(await reset(r.body.recovery_code), 200);
    const e = await x.api('POST', '/v1/events', { token, json: { events: [{ type: 'cloud', at: Date.now(), count: 3, bytes: 500, failed: 0, kinds: {} }] } });
    assert.equal(e.status, 200, JSON.stringify(e.body));
  });

  test('guessing stops after 10 tries, from any phone', async () => {
    await x.join('guess@example.com');
    let last;
    for (let i = 0; i < 11; i++) last = await x.api('POST', '/v1/cloud/login', { token: await x.phone(), json: { email: 'guess@example.com', password: `guess ${i}` } });
    assert.equal(last.status, 429);
    assert.equal((await x.api('POST', '/v1/cloud/login', { token: await x.phone(), json: { email: 'guess@example.com', password: 'correct horse' } })).status, 429);
  });

  test('limits: one file, one account; an upload under way counts', async () => {
    const { token } = await x.join('full@example.com');
    assert.equal((await x.begin(token, randomBytes(15_001))).status, 413);
    const big = randomBytes(14_000);
    assert.equal((await x.begin(token, big)).status, 200);
    const r = await x.begin(token, randomBytes(7_000));
    assert.equal(r.status, 507);
    assert.match(r.body.error, /full/);
    assert.equal((await x.begin(token, big)).status, 200, 'the one under way may go on');
  });

  test('a disk that is too full refuses new files, says so in the log, and old files still open', async () => {
    const { token } = await x.join('disk@example.com');
    const old = randomBytes(500);
    const { id } = await x.upload(token, old);
    const before = config.cloud.minFreeBytes;
    config.cloud.minFreeBytes = 1e18;
    try {
      assert.equal((await x.begin(token, randomBytes(100))).status, 507);
      assert.match(await diskFull(config.cloud), /CLOUD_KEEP_FREE_GB/);
      assert.ok(x.lines.some((l) => /refused: the disk of .* has .* free/.test(l)));
      assert.deepEqual(Buffer.from(await (await x.raw('GET', `/v1/cloud/files/${id}`, { token })).arrayBuffer()), old);
    } finally { config.cloud.minFreeBytes = before; }
    assert.equal(await diskFull(config.cloud), null);
  });

  test('small pictures, pages, deleting one file and the whole account', async () => {
    const { token } = await x.join('clear@example.com');
    const ids = [];
    for (let i = 0; i < 5; i++) ids.push((await x.upload(token, randomBytes(50 + i))).id);
    const jpg = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), randomBytes(50)]);
    assert.equal((await x.raw('PUT', `/v1/cloud/files/${ids[0]}/thumb`, { token, body: 'text' })).status, 400);
    assert.equal((await x.raw('PUT', `/v1/cloud/files/${ids[0]}/thumb`, { token, body: jpg })).status, 200);
    assert.deepEqual(Buffer.from(await (await x.raw('GET', `/v1/cloud/files/${ids[0]}/thumb`, { token })).arrayBuffer()), jpg);
    const seen = [];
    let next = null;
    do { const p = (await x.api('GET', `/v1/cloud/files?limit=2${next ? `&before=${next}` : ''}`, { token })).body; seen.push(...p.files.map((f) => f.id)); next = p.next; } while (next);
    assert.deepEqual([...seen].sort(), [...ids].sort(), 'every file once');

    assert.equal((await x.api('DELETE', `/v1/cloud/files/${ids[0]}`, { token })).status, 200);
    assert.ok(!kept().some((f) => f.includes(ids[0])), 'file and small picture are gone');
    assert.equal((await x.api('POST', '/v1/cloud/account/delete', { token, json: { password: 'not it' } })).status, 403);
    assert.equal((await x.api('POST', '/v1/cloud/account/delete', { token, json: { password: 'correct horse' } })).body.signed_in, false);
    assert.ok(!kept().some((f) => ids.some((id) => f.includes(id))));
    assert.equal(await x.db.accountByEmail('clear@example.com'), null);
  });

  test('uploads left alone for a week are cleared; finished files stay', async () => {
    const { token } = await x.join('week@example.com');
    const { id } = await x.upload(token, randomBytes(60));
    const part = randomBytes(1500);
    const b = await x.begin(token, part);
    await x.put(token, b.body.id, 0, part.subarray(0, 1000));
    const cloud = createCloud({ config, db: x.db, log: () => {} });
    await cloud.sweep(Date.now() + 6 * 24 * 3600_000);
    assert.equal((await x.begin(token, part)).body.offset, 1000);
    assert.ok((await cloud.sweep(Date.now() + 8 * 24 * 3600_000)) >= 1);
    assert.ok(!kept().some((f) => f.includes(b.body.id)));
    assert.equal((await x.finish(token, id)).body.done, true);
  });
}); });

test('what is wrong with S3 is said in words, and the cloud comes on once it is put right', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const s3 = await fakeS3();
  const dir = mkdtempSync(path.join(tmpdir(), 'sift-cloud-'));
  const db = { cloudUsage: async () => ({ files: 0 }), stalledUploads: async () => [] };
  const make = (settings) => createCloud({ config: testConfig(dir, { s3: { ...s3.settings, ...settings } }), db, log: () => {} });
  const says = async (settings) => { const c = make(settings); await c.start(); return c.info.problem; };
  assert.match(await says({ bucket: 'nope' }), /no bucket with the name/);
  assert.match(await says({ region: 'us-east-1' }), /AWS_REGION/);
  for (const [status, code, text] of [[403, 'InvalidAccessKeyId', /AWS_ACCESS_KEY_ID/], [403, 'SignatureDoesNotMatch', /AWS_SECRET_ACCESS_KEY/], [403, 'AccessDenied', /DEPLOY\.md/]]) {
    s3.fault = () => [status, code];
    assert.match(await says(), text);
  }
  const c = make();
  await c.start();
  assert.equal(c.info.on, false);
  await assert.rejects(c.handle({}, {}, new URL('http://x/v1/cloud'), {}), { status: 503 });
  s3.fault = () => undefined;
  t.mock.timers.tick(60_000);
  for (let i = 0; i < 200 && !c.info.on; i++) await new Promise((r) => { setImmediate(r); });
  assert.equal(c.info.on, true, 'without a restart');
  await s3.close();
  rmSync(dir, { recursive: true, force: true });
});

test('encryption: any part on its own gives the same bytes; a changed or swapped small thing is refused', () => {
  const crypt = createCrypt(KEY);
  const buf = randomBytes(5000);
  const whole = crypt.file('one').update(buf);
  for (const at of [0, 1, 15, 16, 17, 900, 4096]) assert.deepEqual(crypt.file('one', at).update(buf.subarray(at)), whole.subarray(at));
  assert.deepEqual(crypt.file('one').update(whole), buf);
  assert.notDeepEqual(crypt.file('two').update(buf), whole, 'every file has its own key');
  assert.notDeepEqual(createCrypt('cd'.repeat(32)).file('one').update(buf), whole);
  const box = crypt.seal(Buffer.from('name'), 'a');
  assert.equal(crypt.open(box, 'a').toString(), 'name');
  assert.throws(() => crypt.open(box, 'b'));
  box[box.length - 1] ^= 1;
  assert.throws(() => crypt.open(box, 'a'));
});

test('without S3_BUCKET and CLOUD_DIR the cloud is off and the rest works', async () => {
  const x = await boot(testConfig(undefined));
  assert.deepEqual((await x.api('GET', '/health')).body.cloud, { on: false });
  assert.equal((await x.api('GET', '/v1/cloud', { token: await x.phone() })).status, 503);
  await x.close();
});
