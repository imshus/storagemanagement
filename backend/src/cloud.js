// "Move to cloud": people keep files on this server and free space on their phone.
// The phone deletes its own copy only after /finish has read the stored file back and
// found the same sha256, so /finish must never say "done" for anything else.
//
// Off unless CLOUD_DIR is set. Files lie in CLOUD_DIR/<account>/<file id>.bin; names,
// sizes and accounts are in the database. Back up CLOUD_DIR: it may hold the only copy.
import { createHash, randomBytes, randomInt, randomUUID, scrypt, timingSafeEqual } from 'node:crypto';
import { createReadStream } from 'node:fs';
import fs from 'node:fs/promises';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';
import { promisify } from 'node:util';
import { HttpError, readBody, readJson, send } from './http.js';

const HASH_RE = /^[0-9a-f]{64}$/;
const ID_RE = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const EMAIL_RE = /^[^\s@]{1,64}@[^\s@]+\.[^\s@]{2,}$/;
const CODE_LETTERS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // no I, O, 0, 1
const MAX_THUMB = 200_000;
const STALLED_MS = 7 * 24 * 3600_000;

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

const line = (v, max) => String(v ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, max);

export function createCloud({ config, db, log = console.log }) {
  const c = config.cloud;
  if (!c?.dir) {
    return { on: false, info: { on: false }, handle: async () => { throw new HttpError(503, 'cloud storage is not set up on this server'); }, sweep: async () => 0 };
  }

  const file = (f, ext) => path.join(c.dir, f.account_id, `${f.id}.${ext}`);
  const sizeOf = async (p) => { try { return (await fs.stat(p)).size; } catch (e) { if (e.code === 'ENOENT') return -1; throw e; } };
  const drop = async (f) => { for (const ext of ['part', 'bin', 'jpg']) await fs.rm(file(f, ext), { force: true }); };
  const shown = (f) => ({ id: f.id, sha256: f.sha256, size: f.size, name: f.name, path: f.path, kind: f.kind, taken_at: f.taken_at, saved_at: f.done_at, thumb: Boolean(f.thumb) });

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
    const st = await fs.statfs(c.dir);
    if ((await db.cloudUsage(null)).reserved + bytes > c.totalBytes || st.bavail * st.bsize - bytes < c.minFreeBytes) {
      log('cloud: the server is out of space');
      throw new HttpError(507, 'The cloud has no space left at the moment');
    }
  }

  async function sha256Of(p) {
    const h = createHash('sha256');
    for await (const chunk of createReadStream(p, { highWaterMark: 1 << 20 })) h.update(chunk);
    return h.digest('hex');
  }

  async function begin(accountId, body) {
    const sha256 = String(body?.sha256 ?? '');
    const size = Number(body?.size);
    if (!HASH_RE.test(sha256)) throw new HttpError(400, '"sha256" must be a lowercase sha256 hex string');
    if (!Number.isSafeInteger(size) || size <= 0) throw new HttpError(400, '"size" must be the size in bytes');
    const taken = Number(body.taken_at);
    const about = { name: line(body.name, 255), path: line(body.path, 1000), kind: line(body.kind, 40), taken_at: Number.isSafeInteger(taken) && taken > 0 ? taken : 0 };
    let f = await db.cloudFileByHash(accountId, sha256);
    if (f && f.size !== size) throw new HttpError(400, '"size" does not match this file');
    if (!f) {
      await room(accountId, size);
      f = { id: randomUUID(), account_id: accountId, sha256, size, ...about, state: 'up', thumb: 0, created_at: Date.now(), updated_at: Date.now(), done_at: 0 };
      if (!(await db.addCloudFile(f))) f = await db.cloudFileByHash(accountId, sha256); // another request was faster
    } else if (f.state !== 'done') {
      await db.updateCloudFile(f.id, { ...about, updated_at: Date.now() });
    }
    if (f.state === 'done') {
      if ((await sizeOf(file(f, 'bin'))) === size) return { id: f.id, offset: size, done: true };
      log(`cloud: stored file ${f.id} is missing, it is uploaded again`);
      await db.updateCloudFile(f.id, { state: 'up', done_at: 0, updated_at: Date.now() });
    }
    return { id: f.id, offset: Math.max(0, await sizeOf(file(f, 'part'))), done: false };
  }

  async function append(f, offset, req) {
    const buf = await readBody(req, c.chunkBytes);
    return alone(f.id, async () => {
      const now = await db.cloudFile(f.id); // it may have changed while this part was on its way
      if (!now) throw new HttpError(404, 'no such file');
      if (now.state === 'done') throw new HttpError(409, 'This file is complete already', { offset: f.size });
      const p = file(f, 'part');
      const have = Math.max(0, await sizeOf(p));
      if (offset !== have) throw new HttpError(409, 'The upload goes on at another place', { offset: have });
      if (have + buf.length > f.size) throw new HttpError(400, 'More bytes than the file has');
      await fs.mkdir(path.dirname(p), { recursive: true, mode: 0o700 });
      const h = await fs.open(p, have ? 'r+' : 'w', 0o600);
      try { await h.write(buf, 0, buf.length, have); } finally { await h.close(); }
      return { offset: have + buf.length };
    });
  }

  /** Reads the stored file back. Only when every byte is right does the phone hear "done". */
  const finish = (id) => alone(id, async () => {
    const f = await db.cloudFile(id);
    if (!f) throw new HttpError(404, 'no such file');
    const from = file(f, f.state === 'done' ? 'bin' : 'part');
    const have = await sizeOf(from);
    if (have !== f.size && f.state !== 'done') throw new HttpError(409, 'The upload is not complete', { offset: Math.max(0, have) });
    if (have !== f.size || (await sha256Of(from)) !== f.sha256) {
      await drop(f);
      await db.updateCloudFile(f.id, { state: 'up', thumb: 0, done_at: 0, updated_at: Date.now() });
      log(`cloud: file ${f.id} was damaged, it has to be uploaded again`);
      throw new HttpError(422, 'The file was damaged on the way. Send it again.', { offset: 0 });
    }
    if (f.state !== 'done') {
      const h = await fs.open(from, 'r+');
      try { await h.sync(); } finally { await h.close(); }
      await fs.rename(from, file(f, 'bin'));
      if (process.platform !== 'win32') { // the new name must survive a power cut too
        const d = await fs.open(path.dirname(from));
        try { await d.sync(); } finally { await d.close(); }
      }
      await db.updateCloudFile(f.id, { state: 'done', done_at: Date.now(), updated_at: Date.now() });
    }
    return { id: f.id, done: true, sha256: f.sha256, size: f.size };
  });

  /** Sends a file, or a part of it ("Range: bytes=500-") so a broken download can go on. */
  async function download(req, res, p, type) {
    const size = await sizeOf(p);
    if (size < 0) throw new HttpError(404, 'no such file');
    const m = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '');
    const start = m ? Number(m[1]) : 0;
    const end = m && m[2] ? Math.min(Number(m[2]), size - 1) : size - 1;
    if (start > end) throw new HttpError(416, 'nothing there');
    const head = { 'content-type': type, 'content-length': end - start + 1, 'accept-ranges': 'bytes', 'cache-control': 'private, no-store', 'x-content-type-options': 'nosniff' };
    if (m) head['content-range'] = `bytes ${start}-${end}/${size}`;
    res.writeHead(m ? 206 : 200, head);
    await pipeline(createReadStream(p, { start, end }), res).catch(() => {}); // the phone went away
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
      await db.deleteAccount(id);
      await fs.rm(path.join(c.dir, id), { recursive: true, force: true });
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
      await fs.mkdir(path.dirname(file(f, 'jpg')), { recursive: true, mode: 0o700 });
      await fs.writeFile(file(f, 'jpg'), buf, { mode: 0o600 });
      await db.updateCloudFile(f.id, { thumb: 1 });
      send(res, 200, { ok: true });
    },
    'GET ': async (req, res, url, f) => { if (f.state !== 'done') throw new HttpError(404, 'no such file'); await download(req, res, file(f, 'bin'), 'application/octet-stream'); },
    'GET /thumb': async (req, res, url, f) => download(req, res, file(f, 'jpg'), 'image/jpeg'),
    'DELETE ': async (req, res, url, f) => alone(f.id, async () => { await db.deleteCloudFile(f.id); await drop(f); send(res, 200, { ok: true }); }),
  };

  return {
    on: true,
    info: { on: true, max_file_bytes: c.maxFileBytes, quota_bytes: c.quotaBytes },

    async handle(req, res, url, device) {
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

    /** Forgets uploads that nobody went on with for a week. */
    async sweep(now = Date.now()) {
      const old = await db.stalledUploads(now - STALLED_MS);
      for (const f of old) await alone(f.id, async () => { await db.deleteCloudFile(f.id); await drop(f); });
      return old.length;
    },
  };
}
