// "Move to cloud": people keep files on this server and free space on their phone.
// The phone deletes its own copy only after /finish has read the file back, found the same
// sha256 and stored it, so /finish must never say "done" for anything else.
//
// Off unless CLOUD_KEY and S3_BUCKET (or CLOUD_DIR) are set. Parts are encrypted as they
// arrive and collected in CLOUD_DIR/<account>/<file id>.part; the whole file then goes to
// storage.js as <account>/<file id>.bin. Names, sizes and accounts are in the database.
import { createHash, randomBytes, randomInt, randomUUID, scrypt, timingSafeEqual } from 'node:crypto';
import { createReadStream } from 'node:fs';
import fs from 'node:fs/promises';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';
import { promisify } from 'node:util';
import { createCrypt, KEY_RE } from './crypt.js';
import { HttpError, readBody, readJson, send } from './http.js';
import { checkStorage, createStorage, Problem, sizeOf } from './storage.js';

const HASH_RE = /^[0-9a-f]{64}$/;
const ID_RE = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const EMAIL_RE = /^[^\s@]{1,64}@[^\s@]+\.[^\s@]{2,}$/;
const CODE_LETTERS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // no I, O, 0, 1
const MAX_THUMB = 200_000;
const STALLED_MS = 7 * 24 * 3600_000;
const PRIVATE = { 'cache-control': 'private, no-store', 'x-content-type-options': 'nosniff' };

const derive = promisify(scrypt);
const COST = { N: 32_768, r: 8, p: 3, maxmem: 64 * 1024 * 1024 };

async function hashPassword(password) {
  const salt = randomBytes(16);
  return `s1$${salt.toString('base64url')}$${(await derive(password, salt, 32, COST)).toString('base64url')}`;
}

async function passwordOk(password, stored) {
  const [v, salt, want] = String(stored).split('$');
  if (v !== 's1') return false;
  return timingSafeEqual(await derive(password, Buffer.from(salt, 'base64url'), 32, COST), Buffer.from(want, 'base64url'));
}

const sha = (s) => createHash('sha256').update(s).digest('hex');
const plainCode = (s) => String(s ?? '').toUpperCase().replace(/[^A-Z0-9]/g, '');

/** 20 letters (100 bits), shown once: the only way back in when the password is forgotten. */
function newCode() {
  const all = Array.from({ length: 20 }, () => CODE_LETTERS[randomInt(CODE_LETTERS.length)]).join('');
  return all.match(/.{5}/g).join('-');
}

const gb = (n) => `${(n / 1e9).toFixed(n < 1e8 ? 3 : 1)} GB`;

/** Uploads are collected on this server's disk. Why [bytes] more do not fit there, or null. */
export async function diskFull(c, bytes = 0) {
  const st = await fs.statfs(c.dir);
  const free = st.bavail * st.bsize;
  return free - bytes < c.minFreeBytes ? `the disk of ${c.dir} has ${gb(free)} free, and CLOUD_KEEP_FREE_GB keeps ${gb(c.minFreeBytes)} of it free` : null;
}

const line = (v, max) => String(v ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, max);

export function createCloud({ config, db, log = console.log }) {
  const c = config.cloud;
  const off = (problem) => {
    if (problem) log(`cloud: off. ${problem}`);
    return { info: { on: false, ...(problem ? { problem } : {}) }, handle: async () => { throw new HttpError(503, 'cloud storage is not set up on this server'); }, start: async () => {}, sweep: async () => 0 };
  };
  if (!c?.dir) return off();
  if (!KEY_RE.test(c.key ?? '')) return off(c.key ? 'CLOUD_KEY must be 64 characters, 0-9 and a-f' : 'CLOUD_KEY is not set');

  const crypt = createCrypt(c.key);
  const storage = createStorage(c);
  // Trouble with the storage is not the phone's fault: it keeps its file and tries again later.
  const store = Object.fromEntries(['put', 'same', 'size', 'read', 'write', 'get', 'remove', 'removeAll'].map((k) => [k, async (...a) => {
    try { return await storage[k](...a); } catch (e) {
      log(`cloud: ${storage.explain(e)}`);
      throw new HttpError(503, 'The cloud storage does not answer. Try again later.');
    }
  }]));

  const part = (f) => path.join(c.dir, f.account_id, `${f.id}.part`);
  const key = (f, ext) => `${f.account_id}/${f.id}.${ext}`;
  const drop = async (f) => { await store.remove([key(f, 'bin'), key(f, 'jpg')]); await fs.rm(part(f), { force: true }); };
  const shown = (f) => ({ id: f.id, sha256: f.sha256, size: f.size, name: crypt.openText(f.name, `${f.id} name`), path: crypt.openText(f.path, `${f.id} path`), kind: f.kind, taken_at: f.taken_at, saved_at: f.done_at, thumb: Boolean(f.thumb) });

  // One request at a time per file: two uploads of the same file would write over each other.
  const busy = new Map();
  async function alone(id, job) {
    const before = busy.get(id) ?? Promise.resolve();
    const mine = before.catch(() => {}).then(job);
    busy.set(id, mine);
    try { return await mine; } finally { if (busy.get(id) === mine) busy.delete(id); }
  }

  // At most 10 tries in 15 minutes for one email address, and for one phone.
  const tries = new Map();
  function attempt(...keys) {
    const now = Date.now();
    if (tries.size > 10_000) for (const [k, t] of tries) if (t.until < now) tries.delete(k);
    for (const k of keys) {
      const t = tries.get(k);
      if (t && t.until > now && t.n >= 10) throw new HttpError(429, 'Too many tries. Wait 15 minutes.');
    }
    for (const k of keys) {
      const t = tries.get(k);
      if (!t || t.until <= now) tries.set(k, { n: 1, until: now + 15 * 60_000 }); else t.n++;
    }
    return () => keys.forEach((k) => tries.delete(k));
  }

  function emailOf(body) {
    const email = String(body?.email ?? '').trim().toLowerCase();
    if (email.length > 200 || !EMAIL_RE.test(email)) throw new HttpError(400, 'This is not an email address');
    return email;
  }

  function newPassword(v) {
    const p = String(v ?? '');
    if (p.length < 8 || p.length > 200) throw new HttpError(400, 'The password needs at least 8 characters');
    return p;
  }

  async function status(accountId) {
    const base = { on: true, max_file_bytes: c.maxFileBytes, chunk_bytes: c.chunkBytes };
    const a = accountId ? await db.accountById(accountId) : null;
    if (!a) return { ...base, signed_in: false };
    const u = await db.cloudUsage(a.id);
    return { ...base, signed_in: true, email: a.email, files: u.files, used_bytes: u.bytes, quota_bytes: c.quotaBytes };
  }

  /** Is there room for [bytes] more: for this account, for the whole server, and on the disk? */
  async function room(accountId, bytes) {
    if (bytes > c.maxFileBytes) throw new HttpError(413, 'This file is too large for the cloud');
    if ((await db.cloudUsage(accountId)).reserved + bytes > c.quotaBytes) throw new HttpError(507, 'Your cloud storage is full');
    const full = (await db.cloudUsage(null)).reserved + bytes > c.totalBytes ? `all accounts together have used CLOUD_GB_TOTAL (${gb(c.totalBytes)})` : await diskFull(c, bytes);
    if (full) {
      log(`cloud: a file of ${gb(bytes)} is refused: ${full}`);
      throw new HttpError(507, 'The cloud has no space left at the moment');
    }
  }

  /** Reads the encrypted file back. The sha256 of it as it lies there, or null when it does not decrypt to the file the phone has. */
  async function proof(f) {
    const stored = createHash('sha256');
    const plain = createHash('sha256');
    const d = crypt.file(f.id);
    for await (const chunk of createReadStream(part(f), { highWaterMark: 1 << 20 })) { stored.update(chunk); plain.update(d.update(chunk)); }
    return plain.digest('hex') === f.sha256 ? stored.digest('hex') : null;
  }

  async function begin(accountId, body) {
    const sha256 = String(body?.sha256 ?? '');
    const size = Number(body?.size);
    if (!HASH_RE.test(sha256)) throw new HttpError(400, '"sha256" must be a lowercase sha256 hex string');
    if (!Number.isSafeInteger(size) || size <= 0) throw new HttpError(400, '"size" must be the size in bytes');
    const taken = Number(body.taken_at);
    const about = (id) => ({ name: crypt.sealText(line(body.name, 255), `${id} name`), path: crypt.sealText(line(body.path, 1000), `${id} path`), kind: line(body.kind, 40), taken_at: Number.isSafeInteger(taken) && taken > 0 ? taken : 0 });
    let f = await db.cloudFileByHash(accountId, sha256);
    if (f && f.size !== size) throw new HttpError(400, '"size" does not match this file');
    if (!f) {
      await room(accountId, size);
      const id = randomUUID();
      f = { id, account_id: accountId, sha256, size, ...about(id), state: 'up', thumb: 0, created_at: Date.now(), updated_at: Date.now(), done_at: 0, stored_sha256: '' };
      if (!(await db.addCloudFile(f))) f = await db.cloudFileByHash(accountId, sha256); // another request was faster
    } else if (f.state !== 'done') {
      await db.updateCloudFile(f.id, { ...about(f.id), updated_at: Date.now() });
    }
    if (f.state === 'done') {
      if ((await store.size(key(f, 'bin'))) === size) return { id: f.id, offset: size, done: true };
      log(`cloud: stored file ${f.id} is missing, it is uploaded again`);
      await db.updateCloudFile(f.id, { state: 'up', done_at: 0, updated_at: Date.now() });
    }
    return { id: f.id, offset: Math.max(0, await sizeOf(part(f))), done: false };
  }

  async function append(f, offset, req) {
    const buf = await readBody(req, c.chunkBytes);
    return alone(f.id, async () => {
      const now = await db.cloudFile(f.id); // it may have changed while this part was on its way
      if (!now) throw new HttpError(404, 'no such file');
      if (now.state === 'done') throw new HttpError(409, 'This file is complete already', { offset: f.size });
      const p = part(f);
      const have = Math.max(0, await sizeOf(p));
      if (offset !== have) throw new HttpError(409, 'The upload goes on at another place', { offset: have });
      if (have + buf.length > f.size) throw new HttpError(400, 'More bytes than the file has');
      await fs.mkdir(path.dirname(p), { recursive: true, mode: 0o700 });
      const h = await fs.open(p, have ? 'r+' : 'w', 0o600);
      try { await h.write(crypt.file(f.id, have).update(buf), 0, buf.length, have); } finally { await h.close(); }
      return { offset: have + buf.length };
    });
  }

  /** Only when every byte is right, and stored, does the phone hear "done". */
  const finish = (id) => alone(id, async () => {
    const f = await db.cloudFile(id);
    if (!f) throw new HttpError(404, 'no such file');
    const again = async () => { // the next upload writes over what is stored
      await fs.rm(part(f), { force: true });
      await db.updateCloudFile(f.id, { state: 'up', thumb: 0, done_at: 0, updated_at: Date.now() });
      log(`cloud: file ${f.id} was damaged, it has to be uploaded again`);
      throw new HttpError(422, 'The file was damaged on the way. Send it again.', { offset: 0 });
    };
    if (f.state === 'done') {
      if (!(await store.same(key(f, 'bin'), f.size, f.stored_sha256))) await again();
    } else {
      const have = await sizeOf(part(f));
      if (have !== f.size) throw new HttpError(409, 'The upload is not complete', { offset: Math.max(0, have) });
      const stored_sha256 = (await proof(f)) ?? (await again());
      await store.put(key(f, 'bin'), part(f), f.size, stored_sha256);
      await db.updateCloudFile(f.id, { state: 'done', stored_sha256, done_at: Date.now(), updated_at: Date.now() });
      await fs.rm(part(f), { force: true });
      if (!(await db.cloudFile(f.id))) { // the account was deleted meanwhile
        await store.remove([key(f, 'bin')]);
        throw new HttpError(404, 'no such file');
      }
    }
    return { id: f.id, done: true, sha256: f.sha256, size: f.size };
  });

  /** Sends a file, or a part of it ("Range: bytes=500-") so a broken download can go on. */
  async function download(req, res, f) {
    const size = f.size;
    const m = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '');
    const start = m ? Number(m[1]) : 0;
    const end = m && m[2] ? Math.min(Number(m[2]), size - 1) : size - 1;
    if (start > end) throw new HttpError(416, 'nothing there');
    const from = await store.read(key(f, 'bin'), start, end);
    if (!from) throw new HttpError(404, 'no such file');
    const head = { ...PRIVATE, 'content-type': 'application/octet-stream', 'content-length': end - start + 1, 'accept-ranges': 'bytes' };
    if (m) head['content-range'] = `bytes ${start}-${end}/${size}`;
    res.writeHead(m ? 206 : 200, head);
    await pipeline(from, crypt.file(f.id, start), res).catch(() => {}); // the phone went away, or S3 did: it asks for the rest
  }

  const signedIn = (device) => { if (!device.account_id) throw new HttpError(403, 'Sign in to the cloud first'); return device.account_id; };

  const routes = {
    'GET ': async (req, res, url, device) => send(res, 200, await status(device.account_id)),

    'POST /account': async (req, res, url, device) => {
      const body = await readJson(req, 5_000);
      const email = emailOf(body);
      const password = newPassword(body.password);
      attempt(`new:${device.id}`);
      const code = newCode();
      const a = { id: randomUUID(), email, pass: await hashPassword(password), recovery: sha(plainCode(code)), created_at: Date.now() };
      if (!(await db.addAccount(a))) throw new HttpError(409, 'There is an account with this email already. Sign in instead.');
      await db.linkDevice(device.id, a.id);
      send(res, 200, { ...(await status(a.id)), recovery_code: code });
    },

    'POST /login': async (req, res, url, device) => {
      const body = await readJson(req, 5_000);
      const email = emailOf(body);
      const good = attempt(`in:${email}`, `in:${device.id}`);
      const a = await db.accountByEmail(email);
      // Without an account the same work is done, so the time does not tell which emails exist.
      const ok = await passwordOk(String(body.password ?? '').slice(0, 200), a?.pass ?? `s1$${'A'.repeat(22)}$${'A'.repeat(43)}`);
      if (!a || !ok) throw new HttpError(403, 'The email or the password is not right');
      good();
      await db.linkDevice(device.id, a.id);
      send(res, 200, await status(a.id));
    },

    /** Forgotten password: the recovery code sets a new one. Other phones are signed out. */
    'POST /reset': async (req, res, url, device) => {
      const body = await readJson(req, 5_000);
      const email = emailOf(body);
      const password = newPassword(body.password);
      const good = attempt(`in:${email}`, `in:${device.id}`);
      const a = await db.accountByEmail(email);
      const given = Buffer.from(sha(plainCode(body.recovery_code)));
      if (!a || !timingSafeEqual(given, Buffer.from(a.recovery))) throw new HttpError(403, 'The email or the recovery code is not right');
      good();
      const code = newCode();
      await db.updateAccount(a.id, { pass: await hashPassword(password), recovery: sha(plainCode(code)) });
      await db.unlinkDevices(a.id);
      await db.linkDevice(device.id, a.id);
      send(res, 200, { ...(await status(a.id)), recovery_code: code });
    },

    /** A new recovery code; the old one stops working. */
    'POST /account/code': async (req, res, url, device) => {
      const id = signedIn(device);
      const body = await readJson(req, 5_000);
      const good = attempt(`del:${id}`);
      const a = await db.accountById(id);
      if (!a || !(await passwordOk(String(body.password ?? '').slice(0, 200), a.pass))) throw new HttpError(403, 'The password is not right');
      good();
      const code = newCode();
      await db.updateAccount(id, { pass: a.pass, recovery: sha(plainCode(code)) });
      send(res, 200, { recovery_code: code });
    },

    'POST /logout': async (req, res, url, device) => { await db.linkDevice(device.id, null); send(res, 200, await status(null)); },

    /** Everything goes: files, account, sign-ins. */
    'POST /account/delete': async (req, res, url, device) => {
      const id = signedIn(device);
      const body = await readJson(req, 5_000);
      const good = attempt(`del:${id}`);
      const a = await db.accountById(id);
      if (!a || !(await passwordOk(String(body.password ?? '').slice(0, 200), a.pass))) throw new HttpError(403, 'The password is not right');
      good();
      await store.removeAll(`${id}/`); // first: if this fails, the account is still there to try again
      await fs.rm(path.join(c.dir, id), { recursive: true, force: true });
      await db.deleteAccount(id);
      log(`cloud: account ${id} deleted`);
      send(res, 200, await status(null));
    },

    'POST /files': async (req, res, url, device) => send(res, 200, await begin(signedIn(device), await readJson(req, 10_000))),

    'GET /files': async (req, res, url, device) => {
      const limit = Math.min(Math.max(Number(url.searchParams.get('limit') ?? 200) || 200, 1), 500);
      const m = /^(\d+)_([0-9a-f-]{36})$/.exec(url.searchParams.get('before') ?? '');
      const list = await db.cloudFiles(signedIn(device), m ? { at: Number(m[1]), id: m[2] } : null, limit);
      const last = list.at(-1);
      send(res, 200, { files: list.map(shown), next: list.length === limit ? `${last.done_at}_${last.id}` : null });
    },
  };

  const fileRoutes = {
    'PUT ': async (req, res, url, f) => {
      const offset = Number(url.searchParams.get('offset'));
      if (!Number.isSafeInteger(offset) || offset < 0) throw new HttpError(400, '"offset" must be a number');
      send(res, 200, await append(f, offset, req));
    },
    'POST /finish': async (req, res, url, f) => send(res, 200, await finish(f.id)),
    'PUT /thumb': async (req, res, url, f) => {
      const buf = await readBody(req, MAX_THUMB);
      if (buf.length < 4 || buf[0] !== 0xff || buf[1] !== 0xd8) throw new HttpError(400, 'the small picture must be a JPEG');
      await store.write(key(f, 'jpg'), crypt.seal(buf, `${f.id} picture`));
      await db.updateCloudFile(f.id, { thumb: 1 });
      send(res, 200, { ok: true });
    },
    'GET ': async (req, res, url, f) => { if (f.state !== 'done') throw new HttpError(404, 'no such file'); await download(req, res, f); },
    'GET /thumb': async (req, res, url, f) => {
      const buf = f.thumb ? await store.get(key(f, 'jpg')) : null;
      if (!buf) throw new HttpError(404, 'no such picture');
      const jpg = crypt.open(buf, `${f.id} picture`);
      res.writeHead(200, { ...PRIVATE, 'content-type': 'image/jpeg', 'content-length': jpg.length });
      res.end(jpg);
    },
    'DELETE ': async (req, res, url, f) => alone(f.id, async () => { await drop(f); await db.deleteCloudFile(f.id); send(res, 200, { ok: true }); }),
  };

  /** Forgets uploads that nobody went on with for a week. */
  async function sweep(now = Date.now()) {
    const old = await db.stalledUploads(now - STALLED_MS);
    for (const f of old) await alone(f.id, async () => { await drop(f); await db.deleteCloudFile(f.id); });
    return old.length;
  }

  let ready = false;
  let problem = 'The storage has not been checked yet';

  return {
    get info() { return ready ? { on: true, storage: storage.name, max_file_bytes: c.maxFileBytes, quota_bytes: c.quotaBytes } : { on: false, problem }; },

    /** Turns the cloud on once the storage works. If it does not, says why and looks again every minute. */
    async start() {
      try {
        await fs.mkdir(c.dir, { recursive: true, mode: 0o700 });
        await checkStorage(storage, crypt, { known: (await db.cloudUsage(null)).files });
        ready = true;
      } catch (e) {
        const now = e instanceof Problem ? e.message : storage.explain(e);
        if (now !== problem) log(`cloud: off. ${now}`);
        problem = now;
        setTimeout(() => this.start(), 60_000).unref();
        return;
      }
      log(`cloud: on, files go to ${storage.name === 's3' ? `S3 bucket ${c.s3.bucket}` : c.dir}`);
      const full = await diskFull(c);
      if (full) log(`cloud: WARNING, no file can be stored: ${full}`);
      const clear = () => sweep().catch((err) => log(`cloud: cleaning up failed: ${err.message}`));
      setInterval(clear, 12 * 3600_000).unref();
      await clear();
    },

    async handle(req, res, url, device) {
      if (!ready) throw new HttpError(503, 'The cloud is not available at the moment');
      const rest = url.pathname.slice('/v1/cloud'.length);
      const m = /^\/files\/([^/]+)(\/[a-z]+)?$/.exec(rest);
      const route = m ? fileRoutes[`${req.method} ${m[2] ?? ''}`] : routes[`${req.method} ${rest}`];
      if (!route) throw new HttpError(404, `no route for ${req.method} ${url.pathname}`);
      if (!m) return route(req, res, url, device);
      const f = ID_RE.test(m[1]) ? await db.cloudFile(m[1]) : null;
      // Someone else's file looks like no file at all.
      if (!f || f.account_id !== signedIn(device)) throw new HttpError(404, 'no such file');
      return route(req, res, url, f);
    },

    sweep,
  };
}
