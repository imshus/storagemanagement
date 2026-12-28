// SQLite store (Node's built-in node:sqlite, no native module to compile).
// Used when MONGO_DB_URL is not set, and by the tests. Same methods as store/mongo.js;
// these are synchronous, and callers await them so both stores work the same way.
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { DOC_V } from '../documents.js';
import { TAXONOMY_V } from '../taxonomy.js';

const SCHEMA = `
PRAGMA journal_mode = WAL;
PRAGMA busy_timeout = 5000;

CREATE TABLE IF NOT EXISTS devices (
  id          TEXT PRIMARY KEY,
  name        TEXT NOT NULL,
  token_hash  TEXT NOT NULL UNIQUE,
  created_at  INTEGER NOT NULL,
  install_id  TEXT
);

CREATE TABLE IF NOT EXISTS labels (
  hash        TEXT NOT NULL,
  taxonomy_v  INTEGER NOT NULL,
  labels      TEXT NOT NULL,
  top         TEXT NOT NULL,
  caption     TEXT NOT NULL,
  ocr         TEXT NOT NULL DEFAULT '',
  model       TEXT NOT NULL,
  provider    TEXT NOT NULL,
  device_id   TEXT,
  bucket      TEXT,
  first_seen  INTEGER NOT NULL,
  updated_at  INTEGER NOT NULL,
  PRIMARY KEY (hash, taxonomy_v)
);
CREATE INDEX IF NOT EXISTS labels_updated ON labels (taxonomy_v, updated_at);

CREATE TABLE IF NOT EXISTS rules (
  device_id   TEXT PRIMARY KEY,
  rules       TEXT NOT NULL,
  updated_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS settings (
  device_id   TEXT PRIMARY KEY,
  settings    TEXT NOT NULL,
  updated_at  INTEGER NOT NULL
);

-- Which photo hashes are on each phone now (replaced on every scan).
CREATE TABLE IF NOT EXISTS device_media (
  device_id   TEXT NOT NULL,
  hash        TEXT NOT NULL,
  sync_id     TEXT NOT NULL,
  seen_at     INTEGER NOT NULL,
  PRIMARY KEY (device_id, hash)
);

-- Photos the user restored from trash: never counted as "ready to clean" again.
CREATE TABLE IF NOT EXISTS device_kept (
  device_id   TEXT NOT NULL,
  hash        TEXT NOT NULL,
  at          INTEGER NOT NULL,
  PRIMARY KEY (device_id, hash)
);

CREATE TABLE IF NOT EXISTS events (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  device_id   TEXT NOT NULL,
  type        TEXT NOT NULL,
  at          INTEGER NOT NULL,
  count       INTEGER NOT NULL,
  bytes       INTEGER NOT NULL,
  failed      INTEGER NOT NULL,
  kinds       TEXT NOT NULL,
  test_mode   INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS events_device_at ON events (device_id, at);

-- Document labels (kind, title, summary). The document text itself is never stored.
CREATE TABLE IF NOT EXISTS doc_labels (
  hash        TEXT NOT NULL,
  doc_v       INTEGER NOT NULL,
  kind        TEXT NOT NULL,
  confidence  REAL NOT NULL,
  title       TEXT NOT NULL,
  summary     TEXT NOT NULL,
  language    TEXT NOT NULL,
  important   INTEGER NOT NULL,
  sensitive   INTEGER NOT NULL,
  junk        REAL NOT NULL,
  source      TEXT NOT NULL,
  model       TEXT NOT NULL,
  provider    TEXT NOT NULL,
  device_id   TEXT,
  first_seen  INTEGER NOT NULL,
  updated_at  INTEGER NOT NULL,
  PRIMARY KEY (hash, doc_v)
);

-- "Move to cloud": who may use it, and which files are kept (the files are in S3 or CLOUD_DIR; name and path are encrypted).
CREATE TABLE IF NOT EXISTS accounts (
  id          TEXT PRIMARY KEY,
  email       TEXT NOT NULL UNIQUE,
  pass        TEXT NOT NULL,
  recovery    TEXT NOT NULL,
  created_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS cloud_files (
  id          TEXT PRIMARY KEY,
  account_id  TEXT NOT NULL,
  sha256      TEXT NOT NULL,
  size        INTEGER NOT NULL,
  name        TEXT NOT NULL,
  path        TEXT NOT NULL,
  kind        TEXT NOT NULL,
  taken_at    INTEGER NOT NULL,
  state       TEXT NOT NULL,
  thumb       INTEGER NOT NULL,
  created_at  INTEGER NOT NULL,
  updated_at  INTEGER NOT NULL,
  done_at     INTEGER NOT NULL,
  stored_sha256 TEXT NOT NULL DEFAULT '',
  UNIQUE (account_id, sha256)
);
CREATE INDEX IF NOT EXISTS cloud_files_list ON cloud_files (account_id, state, done_at, id);

CREATE TABLE IF NOT EXISTS llm_calls (
  id               INTEGER PRIMARY KEY AUTOINCREMENT,
  ts               INTEGER NOT NULL,
  device_id        TEXT,
  hash             TEXT NOT NULL,
  provider         TEXT NOT NULL,
  model            TEXT NOT NULL,
  ok               INTEGER NOT NULL,
  error            TEXT,
  ms               INTEGER NOT NULL,
  input_tokens     INTEGER NOT NULL,
  cached_tokens    INTEGER NOT NULL,
  output_tokens    INTEGER NOT NULL,
  reasoning_tokens INTEGER NOT NULL,
  cost_usd         REAL NOT NULL
);
`;

function rowToLabel(r) {
  return {
    hash: r.hash,
    labels: JSON.parse(r.labels),
    top: r.top,
    caption: r.caption,
    text: r.ocr ?? '',
    model: r.model,
    taxonomy_v: r.taxonomy_v,
    updated_at: r.updated_at,
  };
}

function rowToDoc(r) {
  return {
    hash: r.hash, kind: r.kind, confidence: r.confidence, title: r.title, summary: r.summary,
    language: r.language, important: r.important === 1, sensitive: r.sensitive === 1, junk: r.junk,
    source: r.source, model: r.model, doc_v: r.doc_v, updated_at: r.updated_at,
  };
}

export function openSqliteStore(file) {
  if (file !== ':memory:') mkdirSync(path.dirname(file), { recursive: true });
  const db = new DatabaseSync(file);
  db.exec(SCHEMA);
  // Databases made before OCR was added lack the column.
  const cols = db.prepare('PRAGMA table_info(labels)').all().map((c) => c.name);
  if (!cols.includes('ocr')) db.exec("ALTER TABLE labels ADD COLUMN ocr TEXT NOT NULL DEFAULT ''");
  // Install id lets a reinstalled app get its own device (and settings) back.
  const devCols = db.prepare('PRAGMA table_info(devices)').all().map((c) => c.name);
  if (!devCols.includes('install_id')) db.exec('ALTER TABLE devices ADD COLUMN install_id TEXT');
  if (!devCols.includes('account_id')) db.exec('ALTER TABLE devices ADD COLUMN account_id TEXT');
  const cloudCols = db.prepare('PRAGMA table_info(cloud_files)').all().map((c) => c.name);
  if (!cloudCols.includes('stored_sha256')) db.exec("ALTER TABLE cloud_files ADD COLUMN stored_sha256 TEXT NOT NULL DEFAULT ''");
  db.exec('CREATE UNIQUE INDEX IF NOT EXISTS devices_install ON devices (install_id) WHERE install_id IS NOT NULL');

  const q = {
    insertDevice: db.prepare('INSERT INTO devices (id, name, token_hash, created_at, install_id) VALUES (?, ?, ?, ?, ?)'),
    deviceByToken: db.prepare('SELECT id, name, account_id FROM devices WHERE token_hash = ?'),
    deviceByInstall: db.prepare('SELECT id, name FROM devices WHERE install_id = ?'),
    rotateToken: db.prepare('UPDATE devices SET token_hash = ?, name = ?, account_id = NULL WHERE id = ?'),
    getSettings: db.prepare('SELECT settings FROM settings WHERE device_id = ?'),
    putSettings: db.prepare(`
      INSERT INTO settings (device_id, settings, updated_at) VALUES (?, ?, ?)
      ON CONFLICT (device_id) DO UPDATE SET settings = excluded.settings, updated_at = excluded.updated_at`),
    addMedia: db.prepare(`
      INSERT INTO device_media (device_id, hash, sync_id, seen_at) VALUES (?, ?, ?, ?)
      ON CONFLICT (device_id, hash) DO UPDATE SET sync_id = excluded.sync_id, seen_at = excluded.seen_at`),
    dropOldMedia: db.prepare('DELETE FROM device_media WHERE device_id = ? AND sync_id <> ?'),
    mediaHashes: db.prepare('SELECT hash FROM device_media WHERE device_id = ?'),
    addKept: db.prepare('INSERT OR IGNORE INTO device_kept (device_id, hash, at) VALUES (?, ?, ?)'),
    kept: db.prepare('SELECT hash FROM device_kept WHERE device_id = ?'),
    addEvent: db.prepare('INSERT INTO events (device_id, type, at, count, bytes, failed, kinds, test_mode) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'),
    eventsSince: db.prepare('SELECT * FROM events WHERE device_id = ? AND at >= ? ORDER BY at DESC LIMIT ?'),
    labelByHash: db.prepare('SELECT * FROM labels WHERE hash = ? AND taxonomy_v = ?'),
    labelsIn: db.prepare(
      'SELECT * FROM labels WHERE taxonomy_v = ? AND hash IN (SELECT value FROM json_each(?))',
    ),
    labelsSince: db.prepare(
      'SELECT * FROM labels WHERE taxonomy_v = ? AND updated_at > ? ORDER BY updated_at, hash LIMIT ?',
    ),
    upsertLabel: db.prepare(`
      INSERT INTO labels (hash, taxonomy_v, labels, top, caption, ocr, model, provider, device_id, bucket, first_seen, updated_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT (hash, taxonomy_v) DO UPDATE SET
        labels = excluded.labels, top = excluded.top, caption = excluded.caption, ocr = excluded.ocr,
        model = excluded.model, provider = excluded.provider, updated_at = excluded.updated_at`),
    getRules: db.prepare('SELECT rules, updated_at FROM rules WHERE device_id = ?'),
    putRules: db.prepare(`
      INSERT INTO rules (device_id, rules, updated_at) VALUES (?, ?, ?)
      ON CONFLICT (device_id) DO UPDATE SET rules = excluded.rules, updated_at = excluded.updated_at`),
    logCall: db.prepare(`
      INSERT INTO llm_calls (ts, device_id, hash, provider, model, ok, error, ms,
        input_tokens, cached_tokens, output_tokens, reasoning_tokens, cost_usd)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`),
    stats: db.prepare(`
      SELECT provider, model, COUNT(*) AS calls, SUM(ok) AS ok,
             SUM(input_tokens) AS input_tokens, SUM(cached_tokens) AS cached_tokens,
             SUM(output_tokens) AS output_tokens, SUM(reasoning_tokens) AS reasoning_tokens,
             ROUND(SUM(cost_usd), 6) AS cost_usd
      FROM llm_calls GROUP BY provider, model ORDER BY calls DESC`),
    labelCount: db.prepare('SELECT COUNT(*) AS n FROM labels WHERE taxonomy_v = ?'),
    docByHash: db.prepare('SELECT * FROM doc_labels WHERE hash = ? AND doc_v = ?'),
    docsIn: db.prepare('SELECT * FROM doc_labels WHERE doc_v = ? AND hash IN (SELECT value FROM json_each(?))'),
    upsertDoc: db.prepare(`
      INSERT INTO doc_labels (hash, doc_v, kind, confidence, title, summary, language, important, sensitive, junk,
        source, model, provider, device_id, first_seen, updated_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT (hash, doc_v) DO UPDATE SET
        kind = excluded.kind, confidence = excluded.confidence, title = excluded.title, summary = excluded.summary,
        language = excluded.language, important = excluded.important, sensitive = excluded.sensitive, junk = excluded.junk,
        source = excluded.source, model = excluded.model, provider = excluded.provider, updated_at = excluded.updated_at`),
    docCount: db.prepare('SELECT COUNT(*) AS n FROM doc_labels WHERE doc_v = ?'),
  };

  return {
    kind: 'sqlite',

    addDevice({ id, name, tokenHash, installId }) {
      q.insertDevice.run(id, name, tokenHash, Date.now(), installId ?? null);
    },
    deviceByInstallId(installId) {
      return q.deviceByInstall.get(installId) ?? null;
    },
    rotateToken(id, tokenHash, name) {
      q.rotateToken.run(tokenHash, name, id);
    },

    getSettings(deviceId) {
      const r = q.getSettings.get(deviceId);
      return r ? JSON.parse(r.settings) : null;
    },
    putSettings(deviceId, settings) {
      q.putSettings.run(deviceId, JSON.stringify(settings), settings.updated_at);
    },

    inventoryAdd(deviceId, syncId, hashes) {
      const now = Date.now();
      db.exec('BEGIN');
      try {
        for (const h of hashes) q.addMedia.run(deviceId, h, syncId, now);
        db.exec('COMMIT');
      } catch (err) {
        db.exec('ROLLBACK');
        throw err;
      }
    },
    inventoryFinish(deviceId, syncId) {
      return Number(q.dropOldMedia.run(deviceId, syncId).changes);
    },
    inventoryHashes(deviceId) {
      return q.mediaHashes.all(deviceId).map((r) => r.hash);
    },

    addKept(deviceId, hashes) {
      const now = Date.now();
      for (const h of hashes) q.addKept.run(deviceId, h, now);
    },
    keptHashes(deviceId) {
      return q.kept.all(deviceId).map((r) => r.hash);
    },

    addEvent(deviceId, e) {
      q.addEvent.run(deviceId, e.type, e.at, e.count, e.bytes, e.failed, JSON.stringify(e.kinds), e.test_mode ? 1 : 0);
    },
    events(deviceId, since, limit) {
      return q.eventsSince.all(deviceId, since, limit).map((r) => ({
        type: r.type, at: r.at, count: r.count, bytes: r.bytes, failed: r.failed,
        kinds: JSON.parse(r.kinds), test_mode: r.test_mode === 1,
      }));
    },
    deviceByTokenHash(tokenHash) {
      return q.deviceByToken.get(tokenHash) ?? null;
    },

    getLabel(hash) {
      const r = q.labelByHash.get(hash, TAXONOMY_V);
      return r ? rowToLabel(r) : null;
    },
    getLabels(hashes) {
      return q.labelsIn.all(TAXONOMY_V, JSON.stringify(hashes)).map(rowToLabel);
    },
    labelsSince(since, limit) {
      return q.labelsSince.all(TAXONOMY_V, since, limit).map(rowToLabel);
    },
    saveLabel({ hash, labels, top, caption, text, model, provider, deviceId, bucket }) {
      const now = Date.now();
      q.upsertLabel.run(
        hash, TAXONOMY_V, JSON.stringify(labels), top, caption, text ?? '', model, provider,
        deviceId ?? null, bucket ?? null, now, now,
      );
      return this.getLabel(hash);
    },

    getDocLabel(hash) {
      const r = q.docByHash.get(hash, DOC_V);
      return r ? rowToDoc(r) : null;
    },
    getDocLabels(hashes) {
      return q.docsIn.all(DOC_V, JSON.stringify(hashes)).map(rowToDoc);
    },
    saveDocLabel(d) {
      const now = Date.now();
      q.upsertDoc.run(
        d.hash, DOC_V, d.kind, d.confidence, d.title, d.summary, d.language, d.important ? 1 : 0, d.sensitive ? 1 : 0,
        d.junk, d.source, d.model, d.provider, d.deviceId ?? null, now, now,
      );
      return this.getDocLabel(d.hash);
    },

    getRules(deviceId) {
      const r = q.getRules.get(deviceId);
      return r ? JSON.parse(r.rules) : [];
    },
    putRules(deviceId, rules) {
      q.putRules.run(deviceId, JSON.stringify(rules), Date.now());
    },

    logCall(c) {
      q.logCall.run(
        Date.now(), c.deviceId ?? null, c.hash, c.provider, c.model, c.ok ? 1 : 0, c.error ?? null,
        c.ms, c.usage.input_tokens, c.usage.cached_tokens, c.usage.output_tokens,
        c.usage.reasoning_tokens, c.costUsd,
      );
    },
    stats() {
      const byModel = q.stats.all();
      const total = byModel.reduce((s, r) => s + (r.cost_usd ?? 0), 0);
      return {
        labels_stored: q.labelCount.get(TAXONOMY_V).n,
        documents_stored: q.docCount.get(DOC_V).n,
        total_cost_usd: Math.round(total * 1e6) / 1e6,
        by_model: byModel,
      };
    },

    // ---- cloud (see cloud.js)
    addAccount(a) {
      return db.prepare('INSERT OR IGNORE INTO accounts (id, email, pass, recovery, created_at) VALUES (?, ?, ?, ?, ?)').run(a.id, a.email, a.pass, a.recovery, a.created_at).changes > 0;
    },
    accountByEmail(email) { return db.prepare('SELECT * FROM accounts WHERE email = ?').get(email) ?? null; },
    accountById(id) { return db.prepare('SELECT * FROM accounts WHERE id = ?').get(id) ?? null; },
    updateAccount(id, { pass, recovery }) { db.prepare('UPDATE accounts SET pass = ?, recovery = ? WHERE id = ?').run(pass, recovery, id); },
    deleteAccount(id) {
      db.prepare('UPDATE devices SET account_id = NULL WHERE account_id = ?').run(id);
      db.prepare('DELETE FROM cloud_files WHERE account_id = ?').run(id);
      db.prepare('DELETE FROM accounts WHERE id = ?').run(id);
    },
    linkDevice(deviceId, accountId) { db.prepare('UPDATE devices SET account_id = ? WHERE id = ?').run(accountId, deviceId); },
    unlinkDevices(accountId) { db.prepare('UPDATE devices SET account_id = NULL WHERE account_id = ?').run(accountId); },
    /** False when this account has the file already. */
    addCloudFile(f) {
      const cols = Object.keys(f);
      return db.prepare(`INSERT OR IGNORE INTO cloud_files (${cols.join(', ')}) VALUES (${cols.map(() => '?').join(', ')})`).run(...Object.values(f)).changes > 0;
    },
    cloudFile(id) { return db.prepare('SELECT * FROM cloud_files WHERE id = ?').get(id) ?? null; },
    cloudFileByHash(accountId, sha256) { return db.prepare('SELECT * FROM cloud_files WHERE account_id = ? AND sha256 = ?').get(accountId, sha256) ?? null; },
    updateCloudFile(id, patch) {
      db.prepare(`UPDATE cloud_files SET ${Object.keys(patch).map((k) => `${k} = ?`).join(', ')} WHERE id = ?`).run(...Object.values(patch), id);
    },
    deleteCloudFile(id) { db.prepare('DELETE FROM cloud_files WHERE id = ?').run(id); },
    cloudFiles(accountId, before, limit) {
      const b = before ?? { at: Number.MAX_SAFE_INTEGER, id: '' };
      return db.prepare("SELECT * FROM cloud_files WHERE account_id = ? AND state = 'done' AND (done_at < ? OR (done_at = ? AND id < ?)) ORDER BY done_at DESC, id DESC LIMIT ?").all(accountId, b.at, b.at, b.id, limit);
    },
    /** Of one account, or of all (null). "reserved" also counts uploads that are under way. */
    cloudUsage(accountId) {
      return { ...db.prepare("SELECT COALESCE(SUM(state = 'done'), 0) AS files, COALESCE(SUM(CASE WHEN state = 'done' THEN size END), 0) AS bytes, COALESCE(SUM(size), 0) AS reserved FROM cloud_files WHERE ?1 IS NULL OR account_id = ?1").get(accountId) };
    },
    stalledUploads(before) { return db.prepare("SELECT * FROM cloud_files WHERE state = 'up' AND updated_at < ?").all(before); },

    close() {
      db.close();
    },
  };
}
