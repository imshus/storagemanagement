// Sift backend: classifies gallery thumbnails with an LLM and stores labels and
// rules. The phone does all moving and deleting; this server never sees full
// images and never stores thumbnails.
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import http from 'node:http';
import { pathToFileURL } from 'node:url';
import { createClassifier } from './classifier.js';
import { checkConfig, loadConfig } from './config.js';
import { openStore } from './store/index.js';
import { createProvider } from './providers/index.js';
import { CATEGORIES, TAXONOMY_V } from './taxonomy.js';

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const HASH_RE = /^[0-9a-f]{64}$/;
const sha256 = (s) => createHash('sha256').update(s).digest();

function send(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(data) });
  res.end(data);
}

async function readBody(req, limit) {
  const declared = Number(req.headers['content-length'] ?? 0);
  if (declared > limit) throw new HttpError(413, `body larger than ${limit} bytes`);
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new HttpError(413, `body larger than ${limit} bytes`);
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(req, limit = 2_000_000) {
  const buf = await readBody(req, limit);
  try {
    return JSON.parse(buf.toString('utf8'));
  } catch {
    throw new HttpError(400, 'body is not valid JSON');
  }
}

async function readMultipart(req, limit) {
  const type = req.headers['content-type'] ?? '';
  if (!type.startsWith('multipart/form-data')) throw new HttpError(415, 'expected multipart/form-data');
  const body = await readBody(req, limit);
  try {
    // Node's built-in fetch Request parses multipart for us.
    return await new Request('http://local/', { method: 'POST', headers: { 'content-type': type }, body }).formData();
  } catch {
    throw new HttpError(400, 'could not parse multipart body');
  }
}

function imageMime(buf) {
  if (buf.length > 3 && buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) return 'image/jpeg';
  if (buf.length > 8 && buf.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return 'image/png';
  if (buf.length > 12 && buf.toString('ascii', 0, 4) === 'RIFF' && buf.toString('ascii', 8, 12) === 'WEBP') return 'image/webp';
  return null;
}

function validateItems(raw, maxBatch) {
  let items;
  try {
    items = JSON.parse(raw);
  } catch {
    throw new HttpError(400, '"items" is not valid JSON');
  }
  if (!Array.isArray(items) || items.length === 0) throw new HttpError(400, '"items" must be a non-empty array');
  if (items.length > maxBatch) throw new HttpError(400, `at most ${maxBatch} items per call`);
  const seen = new Set();
  return items.map((it, i) => {
    if (!it || typeof it !== 'object' || !HASH_RE.test(it.hash ?? '')) {
      throw new HttpError(400, `items[${i}].hash must be a lowercase sha256 hex string`);
    }
    if (seen.has(it.hash)) throw new HttpError(400, `items[${i}].hash is repeated`);
    seen.add(it.hash);
    const n = (v) => (Number.isFinite(Number(v)) ? Number(v) : null);
    return {
      hash: it.hash,
      bucket: String(it.bucket ?? '').slice(0, 200),
      rel_path: String(it.rel_path ?? '').slice(0, 300),
      size: n(it.size),
      width: n(it.width),
      height: n(it.height),
    };
  });
}

function validateRules(body) {
  if (!Array.isArray(body)) throw new HttpError(400, 'rules must be an array');
  if (body.length > CATEGORIES.length) throw new HttpError(400, 'too many rules');
  return body.map((r, i) => {
    if (!r || !CATEGORIES.includes(r.category)) throw new HttpError(400, `rules[${i}].category is not a known category`);
    if (r.action !== 'trash') throw new HttpError(400, `rules[${i}].action must be "trash"`);
    const min = Number(r.min_conf);
    if (!(min >= 0.5 && min <= 1)) throw new HttpError(400, `rules[${i}].min_conf must be between 0.5 and 1`);
    const rule = { category: r.category, action: 'trash', min_conf: min };
    if (r.schedule !== undefined) {
      const s = r.schedule;
      const days = Number(s?.every_days);
      if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(s?.time ?? '') || !(Number.isInteger(days) && days >= 1 && days <= 30)) {
        throw new HttpError(400, `rules[${i}].schedule must be {time:"HH:MM", every_days:1..30}`);
      }
      rule.schedule = { time: s.time, every_days: days };
    }
    return rule;
  });
}

export function createApp({ config, db, provider, log = console.log }) {
  const classifier = createClassifier({ db, provider, config });
  const pairFailures = []; // timestamps of wrong pair codes, for a simple lockout

  function authed(handler) {
    return async (req, res, url) => {
      const m = /^Bearer (\S+)$/.exec(req.headers.authorization ?? '');
      const device = m ? await db.deviceByTokenHash(sha256(m[1]).toString('hex')) : null;
      if (!device) throw new HttpError(401, 'missing or unknown device token');
      return handler(req, res, url, device);
    };
  }

  const routes = {
    'GET /health': async (req, res) =>
      send(res, 200, { ok: true, provider: provider.name, model: provider.model, store: db.kind, taxonomy_v: TAXONOMY_V, categories: CATEGORIES }),

    'POST /v1/devices/register': async (req, res) => {
      const now = Date.now();
      while (pairFailures.length && pairFailures[0] < now - 10 * 60_000) pairFailures.shift();
      if (pairFailures.length >= 10) throw new HttpError(429, 'too many wrong pair codes, wait 10 minutes');
      const body = await readJson(req, 10_000);
      const given = sha256(String(body?.pair_code ?? ''));
      if (!timingSafeEqual(given, sha256(config.pairCode))) {
        pairFailures.push(now);
        throw new HttpError(401, 'wrong pair code');
      }
      const id = randomUUID();
      const token = randomBytes(32).toString('base64url');
      await db.addDevice({ id, name: String(body.name ?? 'phone').slice(0, 100), tokenHash: sha256(token).toString('hex') });
      log(`registered device ${id} (${body.name ?? 'phone'})`);
      send(res, 200, { device_id: id, token });
    },

    'POST /v1/lookup': authed(async (req, res) => {
      const body = await readJson(req);
      const hashes = body?.hashes;
      if (!Array.isArray(hashes) || hashes.length > 5000) throw new HttpError(400, '"hashes" must be an array of at most 5000');
      if (!hashes.every((h) => HASH_RE.test(h))) throw new HttpError(400, 'every hash must be a lowercase sha256 hex string');
      const known = {};
      for (const l of await db.getLabels([...new Set(hashes)])) {
        known[l.hash] = { labels: l.labels, top: l.top, caption: l.caption, model: l.model, taxonomy_v: l.taxonomy_v };
      }
      send(res, 200, { known, unknown: [...new Set(hashes)].filter((h) => !known[h]) });
    }),

    'POST /v1/classify': authed(async (req, res, url, device) => {
      const limit = config.maxBatch * config.maxThumbBytes + 200_000;
      const form = await readMultipart(req, limit);
      const items = validateItems(form.get('items'), config.maxBatch);
      const thumbs = new Map();
      const errors = [];
      const ready = [];
      for (const it of items) {
        const file = form.get(it.hash);
        if (!file || typeof file === 'string') {
          errors.push({ hash: it.hash, error: 'thumbnail missing (form field must be named by the hash)', retryable: true, fatal: false });
          continue;
        }
        const buf = Buffer.from(await file.arrayBuffer());
        const mime = imageMime(buf);
        if (buf.length > config.maxThumbBytes || !mime) {
          errors.push({ hash: it.hash, error: 'thumbnail must be a JPEG, PNG or WEBP under the size limit', retryable: false, fatal: false });
          continue;
        }
        thumbs.set(it.hash, { buf, mime });
        ready.push(it);
      }
      const out = ready.length ? await classifier.classifyBatch(ready, thumbs, device.id) : { results: [], errors: [] };
      const results = out.results.map((l) => ({
        hash: l.hash, labels: l.labels, top: l.top, caption: l.caption, model: l.model, taxonomy_v: l.taxonomy_v, cached: l.cached,
      }));
      const fresh = results.filter((r) => !r.cached).length;
      log(`classify device=${device.id.slice(0, 8)} items=${items.length} new=${fresh} cached=${results.length - fresh} errors=${errors.length + out.errors.length}`);
      send(res, 200, { results, errors: [...errors, ...out.errors] });
    }),

    'GET /v1/rules': authed(async (req, res, url, device) => send(res, 200, await db.getRules(device.id))),

    'PUT /v1/rules': authed(async (req, res, url, device) => {
      const rules = validateRules(await readJson(req, 50_000));
      await db.putRules(device.id, rules);
      send(res, 200, rules);
    }),

    'GET /v1/labels': authed(async (req, res, url) => {
      const since = Number(url.searchParams.get('since') ?? 0);
      if (!Number.isFinite(since) || since < 0) throw new HttpError(400, '"since" must be a millisecond timestamp');
      const limit = 2000;
      const rows = await db.labelsSince(since, limit);
      send(res, 200, {
        labels: rows,
        next_since: rows.length ? rows[rows.length - 1].updated_at : since,
        more: rows.length === limit,
      });
    }),

    'GET /v1/stats': authed(async (req, res) => send(res, 200, await db.stats())),
  };

  return async function handle(req, res) {
    const t0 = Date.now();
    const url = new URL(req.url, 'http://local');
    const route = routes[`${req.method} ${url.pathname}`];
    try {
      if (!route) throw new HttpError(404, `no route for ${req.method} ${url.pathname}`);
      await route(req, res, url);
    } catch (err) {
      const status = err instanceof HttpError ? err.status : 500;
      if (status === 500) log(`ERROR ${req.method} ${url.pathname}: ${err.stack ?? err}`);
      if (!res.headersSent) send(res, status, { error: status === 500 ? 'internal error' : err.message });
      // Stop reading an oversized upload instead of draining it.
      if (status === 413) req.destroy();
    } finally {
      if (url.pathname !== '/health') log(`${req.method} ${url.pathname} -> ${res.statusCode} ${Date.now() - t0}ms`);
    }
  };
}

export async function startServer(config, { log = console.log } = {}) {
  const db = await openStore(config, { log });
  const provider = createProvider(config);
  const server = http.createServer(createApp({ config, db, provider, log }));
  // A classify call with 50 images can take a few minutes.
  server.requestTimeout = 10 * 60_000;
  server.on('close', () => db.close());
  try {
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(config.port, config.host, resolve);
    });
  } catch (err) {
    await db.close();
    if (err.code === 'EADDRINUSE') {
      err.message = `Port ${config.port} is already in use: another Sift server is probably running. Stop it (Ctrl+C in its window) or set PORT to another number.`;
    }
    throw err;
  }
  return { server, db, provider };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const config = loadConfig();
  // --local: listen on this PC only (http://localhost). Nothing on the network can
  // reach it, so when PAIR_CODE is not set a fresh one is made for this run.
  const local = process.argv.includes('--local');
  if (local) config.host = '127.0.0.1';
  let generatedPairCode = null;
  if (local && !config.pairCode) {
    generatedPairCode = randomBytes(6).toString('hex');
    config.pairCode = generatedPairCode;
  }
  const problems = checkConfig(config);
  if (problems.length) {
    console.error(`Cannot start:\n- ${problems.join('\n- ')}\nCopy .env.example to .env and fill it in, or run "npm run local" for this PC only.`);
    process.exit(1);
  }
  let started;
  try {
    started = await startServer(config);
  } catch (err) {
    console.error(`Cannot start: ${err.message}`);
    process.exit(1);
  }
  const { server, db, provider } = started;
  const { port } = server.address();
  const where = db.kind === 'mongo' ? `mongo db=${db.databaseName}` : `sqlite ${config.dbPath}`;
  const shown = local ? 'localhost' : config.host;
  console.log(`Sift backend on http://${shown}:${port}  provider=${provider.name} model=${provider.model}  store=${where}`);
  if (local) {
    console.log(`Local mode: only this PC can connect. Health check: http://localhost:${port}/health`);
    console.log('  Android emulator: http://10.0.2.2:' + port + '   USB phone: run "adb reverse tcp:' + port + ' tcp:' + port + '", then http://localhost:' + port);
    if (generatedPairCode) console.log(`  Pair code for this run: ${generatedPairCode}`);
  }
  if (provider.name === 'mock') console.log('WARNING: mock provider guesses from folder names only. Set OPENAI_API_KEY for real labels.');
  const stop = () => {
    server.close();
    server.closeAllConnections();
    setTimeout(() => process.exit(0), 3000).unref();
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
