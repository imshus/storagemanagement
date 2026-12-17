// Sift backend: classifies gallery thumbnails with an LLM and stores labels and
// rules. The phone does all moving and deleting; this server never sees full
// images and never stores thumbnails.
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import http from 'node:http';
import { pathToFileURL } from 'node:url';
import { createClassifier } from './classifier.js';
import { checkConfig, loadConfig } from './config.js';
import { openStore } from './store/index.js';
import { createProvider } from './providers/index.js';
import { CATEGORIES, TAXONOMY_V } from './taxonomy.js';
import { DOC_KINDS, DOC_V, DocError, MAX_DOC_BATCH, docOut, validateDocs } from './documents.js';
import {
  DEFAULT_SETTINGS, ValidationError, cleanKind, historyTotals, photoRow, rulesFor, summarize, toCsv,
  validateEvent, validateSettings,
} from './library.js';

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

const INSTALL_RE = /^[A-Za-z0-9_-]{8,128}$/;
const SYNC_RE = /^[A-Za-z0-9_-]{6,64}$/;

/** Runs a library validator and turns its message into a 400. */
function checked(fn) {
  try {
    return fn();
  } catch (err) {
    if (err instanceof ValidationError) throw new HttpError(400, err.message);
    throw err;
  }
}

export function createApp({ config, db, provider, log = console.log }) {
  const classifier = createClassifier({ db, provider, config });

  async function settingsOf(deviceId) {
    return (await db.getSettings(deviceId)) ?? structuredClone(DEFAULT_SETTINGS);
  }

  /** The device's labeled photos (from its last inventory) with their labels, plus the gallery size. */
  async function deviceRows(deviceId) {
    const hashes = await db.inventoryHashes(deviceId);
    const rows = [];
    for (let i = 0; i < hashes.length; i += 1000) {
      for (const l of await db.getLabels(hashes.slice(i, i + 1000))) {
        rows.push({ hash: l.hash, labels: l.labels, caption: l.caption, text: l.text ?? '' });
      }
    }
    return { galleryCount: hashes.length, rows };
  }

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
      send(res, 200, {
        ok: true, provider: provider.name, model: provider.model, store: db.kind, taxonomy_v: TAXONOMY_V, categories: CATEGORIES,
        doc_v: DOC_V, doc_kinds: DOC_KINDS,
      }),

    'POST /v1/devices/register': async (req, res) => {
      // Open registration: any app that reaches the server gets its own device token.
      // With install_id, a reinstalled app gets its old device back (settings, history),
      // with a new token; the old token stops working.
      const body = (await readJson(req, 10_000)) ?? {};
      const name = String(body.name ?? 'phone').slice(0, 100);
      const installId = body.install_id == null ? null : String(body.install_id);
      if (installId !== null && !INSTALL_RE.test(installId)) throw new HttpError(400, 'install_id must be 8-128 letters, digits, _ or -');
      const token = randomBytes(32).toString('base64url');
      const tokenHash = sha256(token).toString('hex');
      const known = installId ? await db.deviceByInstallId(installId) : null;
      if (known) {
        await db.rotateToken(known.id, tokenHash, name);
        log(`device ${known.id} came back (${name})`);
        return send(res, 200, { device_id: known.id, token, restored: true });
      }
      const id = randomUUID();
      await db.addDevice({ id, name, tokenHash, installId });
      log(`registered device ${id} (${name})`);
      send(res, 200, { device_id: id, token, restored: false });
    },

    // ---- Home > What to clean, How often; Settings > Cleaning
    'GET /v1/settings': authed(async (req, res, url, device) => send(res, 200, await settingsOf(device.id))),

    'PUT /v1/settings': authed(async (req, res, url, device) => {
      const body = await readJson(req, 20_000);
      const current = await settingsOf(device.id);
      const next = checked(() => validateSettings(body, current));
      next.updated_at = Date.now();
      await db.putSettings(device.id, next);
      await db.putRules(device.id, rulesFor(next));
      send(res, 200, next);
    }),

    // ---- Which photos are on the phone (sent after each scan, in parts)
    'POST /v1/inventory': authed(async (req, res, url, device) => {
      const body = await readJson(req, 600_000);
      const syncId = String(body?.sync_id ?? '');
      const hashes = body?.hashes ?? [];
      if (!SYNC_RE.test(syncId)) throw new HttpError(400, 'sync_id must be 6-64 letters, digits, _ or -');
      if (!Array.isArray(hashes) || hashes.length > 5000) throw new HttpError(400, '"hashes" must be an array of at most 5000');
      if (!hashes.every((h) => HASH_RE.test(h))) throw new HttpError(400, 'every hash must be a lowercase sha256 hex string');
      await db.inventoryAdd(device.id, syncId, [...new Set(hashes)]);
      const out = { stored: new Set(hashes).size };
      if (body.done === true) {
        out.removed = await db.inventoryFinish(device.id, syncId);
        out.total = (await db.inventoryHashes(device.id)).length;
      }
      send(res, 200, out);
    }),

    // ---- Home: "Ready to clean", counts per kind, AI scan progress
    'GET /v1/summary': authed(async (req, res, url, device) => {
      const settings = await settingsOf(device.id);
      const { galleryCount, rows } = await deviceRows(device.id);
      const kept = new Set(await db.keptHashes(device.id));
      send(res, 200, { ...summarize({ galleryCount, rows, kept, settings }), settings });
    }),

    // ---- Photo list: filter by kind, search caption / text in photo, only "ready"; JSON or CSV
    'GET /v1/photos': authed(async (req, res, url, device) => {
      const p = url.searchParams;
      const kind = p.get('kind');
      if (kind && !CATEGORIES.includes(kind)) throw new HttpError(400, '"kind" is not a known kind');
      const q = (p.get('q') ?? '').trim().toLowerCase().slice(0, 100);
      const readyOnly = p.get('ready') === '1';
      const limit = Math.min(Math.max(Number(p.get('limit') ?? 200) || 200, 1), 2000);
      const offset = Math.max(Number(p.get('offset') ?? 0) || 0, 0);
      const settings = await settingsOf(device.id);
      const kept = new Set(await db.keptHashes(device.id));
      const { rows } = await deviceRows(device.id);
      let list = rows
        .filter((r) => !readyOnly || (!kept.has(r.hash) && cleanKind(r.labels, settings)))
        .map(photoRow)
        .filter((x) => !kind || x.kind === kind)
        .filter((x) => !q || x.caption.toLowerCase().includes(q) || x.text.toLowerCase().includes(q));
      if (kind || readyOnly) list.sort((a, b) => b.conf - a.conf);
      if (p.get('format') === 'csv') {
        const csv = toCsv(list);
        res.writeHead(200, {
          'content-type': 'text/csv; charset=utf-8',
          'content-disposition': 'attachment; filename="sift-photos.csv"',
          'content-length': Buffer.byteLength(csv),
        });
        return res.end(csv);
      }
      const total = list.length;
      list = list.slice(offset, offset + limit);
      send(res, 200, { total, offset, photos: list });
    }),

    // ---- Trash and clean history
    'POST /v1/events': authed(async (req, res, url, device) => {
      const body = await readJson(req, 600_000);
      const raw = Array.isArray(body?.events) ? body.events : [body];
      if (raw.length > 100) throw new HttpError(400, 'at most 100 events per call');
      const list = raw.map((e, i) => checked(() => {
        try {
          return validateEvent(e);
        } catch (err) {
          err.message = `events[${i}]: ${err.message}`;
          throw err;
        }
      }));
      for (const e of list) {
        await db.addEvent(device.id, e);
        // Restored photos are never counted as "ready to clean" again.
        if (e.type === 'restore' && e.hashes.length) await db.addKept(device.id, e.hashes);
      }
      send(res, 200, { stored: list.length });
    }),

    'GET /v1/history': authed(async (req, res, url, device) => {
      const days = Math.min(Math.max(Number(url.searchParams.get('days') ?? 7) || 7, 1), 365);
      const since = Date.now() - days * 24 * 3600 * 1000;
      const events = await db.events(device.id, since, 500);
      send(res, 200, { days, totals: historyTotals(events), events });
    }),

    'POST /v1/lookup': authed(async (req, res) => {
      const body = await readJson(req);
      const hashes = body?.hashes;
      if (!Array.isArray(hashes) || hashes.length > 5000) throw new HttpError(400, '"hashes" must be an array of at most 5000');
      if (!hashes.every((h) => HASH_RE.test(h))) throw new HttpError(400, 'every hash must be a lowercase sha256 hex string');
      const known = {};
      for (const l of await db.getLabels([...new Set(hashes)])) {
        known[l.hash] = { labels: l.labels, top: l.top, caption: l.caption, text: l.text ?? '', model: l.model, taxonomy_v: l.taxonomy_v };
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
        hash: l.hash, labels: l.labels, top: l.top, caption: l.caption, text: l.text ?? '', model: l.model, taxonomy_v: l.taxonomy_v, cached: l.cached,
      }));
      const fresh = results.filter((r) => !r.cached).length;
      log(`classify device=${device.id.slice(0, 8)} items=${items.length} new=${fresh} cached=${results.length - fresh} errors=${errors.length + out.errors.length}`);
      send(res, 200, { results, errors: [...errors, ...out.errors] });
    }),

    // ---- Documents: the phone sends the words it read from each file; the AI sorts them
    'POST /v1/documents/lookup': authed(async (req, res) => {
      const body = await readJson(req);
      const hashes = body?.hashes;
      if (!Array.isArray(hashes) || hashes.length > 5000) throw new HttpError(400, '"hashes" must be an array of at most 5000');
      if (!hashes.every((h) => HASH_RE.test(h))) throw new HttpError(400, 'every hash must be a lowercase sha256 hex string');
      const unique = [...new Set(hashes)];
      const known = {};
      for (const l of await db.getDocLabels(unique)) known[l.hash] = docOut(l);
      send(res, 200, { known, unknown: unique.filter((h) => !known[h]) });
    }),

    'POST /v1/documents/classify': authed(async (req, res, url, device) => {
      // At most MAX_DOC_BATCH documents: text up to 8000 characters or one page picture each.
      const body = await readJson(req, 6_000_000);
      let docs;
      try {
        docs = validateDocs(body);
      } catch (err) {
        if (err instanceof DocError) throw new HttpError(400, err.message);
        throw err;
      }
      const out = await classifier.classifyDocs(docs, device.id);
      const results = out.results.map((l) => ({ ...docOut(l), cached: l.cached }));
      const fresh = results.filter((r) => !r.cached).length;
      log(`documents device=${device.id.slice(0, 8)} docs=${docs.length} new=${fresh} cached=${results.length - fresh} errors=${out.errors.length}`);
      send(res, 200, { results, errors: out.errors, max_batch: MAX_DOC_BATCH });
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
  // --local: listen on this PC only (http://localhost); nothing on the network can reach it.
  const local = process.argv.includes('--local');
  if (local) config.host = '127.0.0.1';
  const problems = checkConfig(config);
  if (problems.length) {
    console.error(`Cannot start:\n- ${problems.join('\n- ')}\nCopy .env.example to .env and fill it in.`);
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
