// MongoDB store (used when MONGO_DB_URL is set). Same methods as store/sqlite.js.
// Collections: devices, labels, rules, llm_calls, settings, device_media (which photo
// hashes are on each phone), device_kept (restored photos), events (clean history),
// doc_labels (document kind, title and summary; never the document text).
// accounts and cloud_files ("Move to cloud", see cloud.js; the files themselves are in S3 or on disk).
import dns from 'node:dns';
import { MongoClient } from 'mongodb';
import { DOC_V } from '../documents.js';
import { TAXONOMY_V } from '../taxonomy.js';

function toLabel(d) {
  return {
    hash: d.hash,
    labels: d.labels,
    top: d.top,
    caption: d.caption,
    text: d.text ?? '',
    model: d.model,
    taxonomy_v: d.taxonomy_v,
    updated_at: d.updated_at,
  };
}

function toDoc(d) {
  return {
    hash: d.hash, kind: d.kind, confidence: d.confidence, title: d.title, summary: d.summary,
    language: d.language, important: Boolean(d.important), sensitive: Boolean(d.sensitive), junk: d.junk,
    source: d.source, model: d.model, doc_v: d.doc_v, updated_at: d.updated_at,
  };
}

async function connect(cfg, log) {
  const options = { serverSelectionTimeoutMS: 15_000, appName: 'sift-backend' };
  // Credentials can live in the URL, or in MONGO_DB_USER / MONGO_DB_PASSWORD.
  if (!cfg.url.includes('@') && cfg.user) options.auth = { username: cfg.user, password: cfg.password ?? '' };
  if (cfg.dnsServers.length) dns.setServers(cfg.dnsServers);

  const client = new MongoClient(cfg.url, options);
  try {
    await client.connect();
    return client;
  } catch (err) {
    // mongodb+srv needs a DNS SRV lookup. On some Windows setups Node asks a local
    // resolver (127.0.0.1) that refuses SRV queries even though Windows itself is fine.
    if (!/querySrv/.test(err.message) || cfg.dnsServers.length) throw err;
    const fallback = ['8.8.8.8', '1.1.1.1'];
    log(`MongoDB SRV lookup failed on DNS ${dns.getServers().join(',')}; retrying with ${fallback.join(',')} (set MONGO_DNS_SERVERS to choose)`);
    dns.setServers(fallback);
    const retry = new MongoClient(cfg.url, options);
    await retry.connect();
    return retry;
  }
}

export async function openMongoStore(cfg, { log = console.log } = {}) {
  const client = await connect(cfg, log);
  const db = cfg.dbName ? client.db(cfg.dbName) : client.db();
  const devices = db.collection('devices');
  const labels = db.collection('labels');
  const rules = db.collection('rules');
  const calls = db.collection('llm_calls');
  const settings = db.collection('settings');
  const media = db.collection('device_media');
  const kept = db.collection('device_kept');
  const events = db.collection('events');
  const docLabels = db.collection('doc_labels');
  const accounts = db.collection('accounts');
  const cloudFiles = db.collection('cloud_files');

  await Promise.all([
    devices.createIndex({ token_hash: 1 }, { unique: true }),
    devices.createIndex({ install_id: 1 }, { unique: true, partialFilterExpression: { install_id: { $type: 'string' } } }),
    media.createIndex({ device_id: 1, hash: 1 }, { unique: true }),
    media.createIndex({ device_id: 1, sync_id: 1 }),
    kept.createIndex({ device_id: 1, hash: 1 }, { unique: true }),
    events.createIndex({ device_id: 1, at: -1 }),
    labels.createIndex({ hash: 1, taxonomy_v: 1 }, { unique: true }),
    labels.createIndex({ taxonomy_v: 1, updated_at: 1, hash: 1 }),
    docLabels.createIndex({ hash: 1, doc_v: 1 }, { unique: true }),
    calls.createIndex({ ts: 1 }),
    accounts.createIndex({ email: 1 }, { unique: true }),
    cloudFiles.createIndex({ account_id: 1, sha256: 1 }, { unique: true }),
    cloudFiles.createIndex({ account_id: 1, state: 1, done_at: -1, _id: -1 }),
  ]);

  const row = (d) => { if (!d) return null; const { _id, ...rest } = d; return { id: _id, ...rest }; };
  /** Inserts [o]; false when its unique key is taken. */
  const insert = async (to, { id, ...rest }) => {
    try { await to.insertOne({ _id: id, ...rest }); return true; } catch (err) { if (err.code === 11000) return false; throw err; }
  };

  const store = {
    kind: 'mongo',
    databaseName: db.databaseName,

    async addDevice({ id, name, tokenHash, installId }) {
      const doc = { _id: id, name, token_hash: tokenHash, created_at: Date.now() };
      if (installId) doc.install_id = installId;
      await devices.insertOne(doc);
    },
    async deviceByInstallId(installId) {
      const d = await devices.findOne({ install_id: installId });
      return d ? { id: d._id, name: d.name } : null;
    },
    async rotateToken(id, tokenHash, name) {
      await devices.updateOne({ _id: id }, { $set: { token_hash: tokenHash, name, account_id: null } });
    },

    async getSettings(deviceId) {
      const d = await settings.findOne({ _id: deviceId });
      if (!d) return null;
      const { _id, ...s } = d;
      return s;
    },
    async putSettings(deviceId, s) {
      await settings.replaceOne({ _id: deviceId }, { ...s }, { upsert: true });
    },

    async inventoryAdd(deviceId, syncId, hashes) {
      if (!hashes.length) return;
      const now = Date.now();
      await media.bulkWrite(
        hashes.map((h) => ({
          updateOne: { filter: { device_id: deviceId, hash: h }, update: { $set: { sync_id: syncId, seen_at: now } }, upsert: true },
        })),
        { ordered: false },
      );
    },
    async inventoryFinish(deviceId, syncId) {
      return (await media.deleteMany({ device_id: deviceId, sync_id: { $ne: syncId } })).deletedCount;
    },
    async inventoryHashes(deviceId) {
      return (await media.find({ device_id: deviceId }, { projection: { hash: 1, _id: 0 } }).toArray()).map((d) => d.hash);
    },

    async addKept(deviceId, hashes) {
      if (!hashes.length) return;
      const now = Date.now();
      await kept.bulkWrite(
        hashes.map((h) => ({ updateOne: { filter: { device_id: deviceId, hash: h }, update: { $setOnInsert: { at: now } }, upsert: true } })),
        { ordered: false },
      );
    },
    async keptHashes(deviceId) {
      return (await kept.find({ device_id: deviceId }, { projection: { hash: 1, _id: 0 } }).toArray()).map((d) => d.hash);
    },

    async addEvent(deviceId, e) {
      const { hashes, ...rest } = e;
      await events.insertOne({ device_id: deviceId, ...rest });
    },
    async events(deviceId, since, limit) {
      const docs = await events.find({ device_id: deviceId, at: { $gte: since } }).sort({ at: -1 }).limit(limit).toArray();
      return docs.map(({ _id, device_id, ...e }) => e);
    },
    async deviceByTokenHash(tokenHash) {
      const d = await devices.findOne({ token_hash: tokenHash });
      return d ? { id: d._id, name: d.name, account_id: d.account_id ?? null } : null;
    },

    async getLabel(hash) {
      const d = await labels.findOne({ hash, taxonomy_v: TAXONOMY_V });
      return d ? toLabel(d) : null;
    },
    async getLabels(hashes) {
      return (await labels.find({ taxonomy_v: TAXONOMY_V, hash: { $in: hashes } }).toArray()).map(toLabel);
    },
    async labelsSince(since, limit) {
      const docs = await labels
        .find({ taxonomy_v: TAXONOMY_V, updated_at: { $gt: since } })
        .sort({ updated_at: 1, hash: 1 })
        .limit(limit)
        .toArray();
      return docs.map(toLabel);
    },
    async saveLabel({ hash, labels: scores, top, caption, text, model, provider, deviceId, bucket }) {
      const now = Date.now();
      await labels.updateOne(
        { hash, taxonomy_v: TAXONOMY_V },
        {
          $set: { labels: scores, top, caption, text: text ?? '', model, provider, updated_at: now },
          $setOnInsert: { device_id: deviceId ?? null, bucket: bucket ?? null, first_seen: now },
        },
        { upsert: true },
      );
      return store.getLabel(hash);
    },

    async getDocLabel(hash) {
      const d = await docLabels.findOne({ hash, doc_v: DOC_V });
      return d ? toDoc(d) : null;
    },
    async getDocLabels(hashes) {
      return (await docLabels.find({ doc_v: DOC_V, hash: { $in: hashes } }).toArray()).map(toDoc);
    },
    async saveDocLabel(d) {
      const now = Date.now();
      await docLabels.updateOne(
        { hash: d.hash, doc_v: DOC_V },
        {
          $set: {
            kind: d.kind, confidence: d.confidence, title: d.title, summary: d.summary, language: d.language,
            important: d.important, sensitive: d.sensitive, junk: d.junk, source: d.source,
            model: d.model, provider: d.provider, updated_at: now,
          },
          $setOnInsert: { device_id: d.deviceId ?? null, first_seen: now },
        },
        { upsert: true },
      );
      return store.getDocLabel(d.hash);
    },

    async getRules(deviceId) {
      const d = await rules.findOne({ _id: deviceId });
      return d ? d.rules : [];
    },
    async putRules(deviceId, list) {
      await rules.updateOne({ _id: deviceId }, { $set: { rules: list, updated_at: Date.now() } }, { upsert: true });
    },

    async logCall(c) {
      await calls.insertOne({
        ts: Date.now(), device_id: c.deviceId ?? null, hash: c.hash, provider: c.provider, model: c.model,
        ok: c.ok ? 1 : 0, error: c.error ?? null, ms: c.ms,
        input_tokens: c.usage.input_tokens, cached_tokens: c.usage.cached_tokens,
        output_tokens: c.usage.output_tokens, reasoning_tokens: c.usage.reasoning_tokens,
        cost_usd: c.costUsd,
      });
    },
    async stats() {
      const byModel = await calls.aggregate([
        {
          $group: {
            _id: { provider: '$provider', model: '$model' },
            calls: { $sum: 1 }, ok: { $sum: '$ok' },
            input_tokens: { $sum: '$input_tokens' }, cached_tokens: { $sum: '$cached_tokens' },
            output_tokens: { $sum: '$output_tokens' }, reasoning_tokens: { $sum: '$reasoning_tokens' },
            cost_usd: { $sum: '$cost_usd' },
          },
        },
        { $sort: { calls: -1 } },
      ]).toArray();
      const rows = byModel.map(({ _id, ...r }) => ({ provider: _id.provider, model: _id.model, ...r, cost_usd: Math.round(r.cost_usd * 1e6) / 1e6 }));
      const total = rows.reduce((s, r) => s + r.cost_usd, 0);
      return {
        labels_stored: await labels.countDocuments({ taxonomy_v: TAXONOMY_V }),
        documents_stored: await docLabels.countDocuments({ doc_v: DOC_V }),
        total_cost_usd: Math.round(total * 1e6) / 1e6,
        by_model: rows,
      };
    },

    // ---- cloud (see cloud.js)
    async addAccount(a) { return insert(accounts, a); },
    async accountByEmail(email) { return row(await accounts.findOne({ email })); },
    async accountById(id) { return row(await accounts.findOne({ _id: id })); },
    async updateAccount(id, { pass, recovery }) { await accounts.updateOne({ _id: id }, { $set: { pass, recovery } }); },
    async deleteAccount(id) {
      await devices.updateMany({ account_id: id }, { $set: { account_id: null } });
      await cloudFiles.deleteMany({ account_id: id });
      await accounts.deleteOne({ _id: id });
    },
    async linkDevice(deviceId, accountId) { await devices.updateOne({ _id: deviceId }, { $set: { account_id: accountId } }); },
    async unlinkDevices(accountId) { await devices.updateMany({ account_id: accountId }, { $set: { account_id: null } }); },
    /** False when this account has the file already. */
    async addCloudFile(f) { return insert(cloudFiles, f); },
    async cloudFile(id) { return row(await cloudFiles.findOne({ _id: id })); },
    async cloudFileByHash(accountId, sha256) { return row(await cloudFiles.findOne({ account_id: accountId, sha256 })); },
    async updateCloudFile(id, patch) { await cloudFiles.updateOne({ _id: id }, { $set: patch }); },
    async deleteCloudFile(id) { await cloudFiles.deleteOne({ _id: id }); },
    async cloudFiles(accountId, before, limit) {
      const q = { account_id: accountId, state: 'done' };
      if (before) q.$or = [{ done_at: { $lt: before.at } }, { done_at: before.at, _id: { $lt: before.id } }];
      return (await cloudFiles.find(q).sort({ done_at: -1, _id: -1 }).limit(limit).toArray()).map(row);
    },
    /** Of one account, or of all (null). "reserved" also counts uploads that are under way. */
    async cloudUsage(accountId) {
      const done = { $eq: ['$state', 'done'] };
      const [r] = await cloudFiles.aggregate([
        { $match: accountId ? { account_id: accountId } : {} },
        { $group: { _id: null, files: { $sum: { $cond: [done, 1, 0] } }, bytes: { $sum: { $cond: [done, '$size', 0] } }, reserved: { $sum: '$size' } } },
      ]).toArray();
      return { files: r?.files ?? 0, bytes: r?.bytes ?? 0, reserved: r?.reserved ?? 0 };
    },
    async stalledUploads(before) { return (await cloudFiles.find({ state: 'up', updated_at: { $lt: before } }).toArray()).map(row); },

    /** Test helper: removes this database. Only used on throwaway test databases. */
    async dropDatabase() {
      await db.dropDatabase();
    },

    async close() {
      await client.close();
    },
  };
  return store;
}
