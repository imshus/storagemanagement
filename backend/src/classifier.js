// Runs a batch of thumbnails through the vision provider with a concurrency
// limit, saves each label the moment it arrives (so a crash loses only the
// in-flight images), logs tokens and cost per call, and never calls the model
// twice for the same hash. Documents go the same way, with their own label table.
import { ProviderError } from './providers/errors.js';

export function createClassifier({ db, provider, config }) {
  const inflight = new Map(); // hash -> Promise, so two batches never pay for the same image

  function costOf(u) {
    const p = config.price;
    const fresh = Math.max(0, u.input_tokens - u.cached_tokens);
    return (fresh * p.inputPerM + u.cached_tokens * p.cachedInputPerM + u.output_tokens * p.outputPerM) / 1e6;
  }

  async function runOne(item, thumb, deviceId) {
    const t0 = Date.now();
    const base = { deviceId, hash: item.hash, provider: provider.name };
    let out;
    try {
      out = await provider.classify({ image: thumb.buf, mime: thumb.mime, hint: item });
    } catch (err) {
      const usage = err.usage ?? { input_tokens: 0, cached_tokens: 0, output_tokens: 0, reasoning_tokens: 0 };
      await db.logCall({
        ...base, model: provider.model, ok: false, error: String(err.message).slice(0, 500),
        ms: Date.now() - t0, usage, costUsd: costOf(usage),
      });
      throw err instanceof ProviderError ? err : new ProviderError(String(err.message));
    }
    await db.logCall({ ...base, model: out.model, ok: true, ms: Date.now() - t0, usage: out.usage, costUsd: costOf(out.usage) });
    return db.saveLabel({
      hash: item.hash, labels: out.labels, top: out.top, caption: out.caption, text: out.text ?? '',
      model: out.model, provider: provider.name, deviceId, bucket: item.bucket,
    });
  }

  function classifyOne(item, thumb, deviceId) {
    // Claim the hash before any await, so two batches never pay for the same image.
    let p = inflight.get(item.hash);
    if (!p) {
      p = (async () => {
        const cached = await db.getLabel(item.hash);
        if (cached) return { ...cached, cached: true };
        return { ...(await runOne(item, thumb, deviceId)), cached: false };
      })().finally(() => inflight.delete(item.hash));
      inflight.set(item.hash, p);
    }
    return p;
  }

  /**
   * items: [{hash, bucket, rel_path, ...}], thumbs: Map(hash -> {buf, mime}).
   * Returns within config.replyWithinMs: images still with the AI then come back as
   * {pending: true, retryable: true} errors and keep going here; their labels are saved
   * when ready, so a later /v1/lookup (or classify) gets them without a new model call.
   */
  function classifyBatch(items, thumbs, deviceId) {
    return runBatch(items, (item) => classifyOne(item, thumbs.get(item.hash), deviceId), config);
  }

  // ---- documents: same budget and once-per-hash rules, own label table

  const docInflight = new Map();

  async function runDoc(doc, deviceId) {
    const t0 = Date.now();
    const base = { deviceId, hash: doc.hash, provider: provider.name };
    if (typeof provider.classifyDocument !== 'function') throw new ProviderError(`${provider.name} cannot read documents`, { fatal: true });
    let out;
    try {
      out = await provider.classifyDocument(doc);
    } catch (err) {
      const usage = err.usage ?? { input_tokens: 0, cached_tokens: 0, output_tokens: 0, reasoning_tokens: 0 };
      await db.logCall({
        ...base, model: provider.model, ok: false, error: `doc: ${String(err.message).slice(0, 495)}`,
        ms: Date.now() - t0, usage, costUsd: costOf(usage),
      });
      throw err instanceof ProviderError ? err : new ProviderError(String(err.message));
    }
    await db.logCall({ ...base, model: out.model, ok: true, ms: Date.now() - t0, usage: out.usage, costUsd: costOf(out.usage) });
    const source = doc.text ? 'text' : doc.image ? 'image' : 'name';
    return db.saveDocLabel({ ...out, hash: doc.hash, source, provider: provider.name, deviceId });
  }

  function classifyDocOne(doc, deviceId) {
    let p = docInflight.get(doc.hash);
    if (!p) {
      p = (async () => {
        const cached = await db.getDocLabel(doc.hash);
        if (cached) return { ...cached, cached: true };
        return { ...(await runDoc(doc, deviceId)), cached: false };
      })().finally(() => docInflight.delete(doc.hash));
      docInflight.set(doc.hash, p);
    }
    return p;
  }

  /** docs: validated documents (see documents.js). Same reply budget as classifyBatch. */
  function classifyDocs(docs, deviceId) {
    return runBatch(docs, (d) => classifyDocOne(d, deviceId), config);
  }

  return { classifyBatch, classifyDocs };
}

/**
 * Runs one(item) for every item, config.concurrency at a time, and answers within
 * config.replyWithinMs: items not done by then come back as {pending: true} errors and
 * keep running (their result is saved when ready). A fatal error skips the rest.
 */
export async function runBatch(items, one, config) {
  const results = [];
  const errors = [];
  const done = new Set();
  let next = 0;
  let fatal = null;
  let replied = false;

  async function worker() {
    while (next < items.length) {
      const item = items[next++];
      if (fatal) {
        if (!replied) errors.push({ hash: item.hash, error: `skipped: ${fatal}`, retryable: false, fatal: true });
        done.add(item.hash);
        continue;
      }
      try {
        const label = await one(item);
        if (!replied) results.push(label);
      } catch (err) {
        if (!replied) errors.push({ hash: item.hash, error: err.message, retryable: !err.fatal, fatal: Boolean(err.fatal) });
        if (err.fatal) fatal = err.message;
      }
      done.add(item.hash);
    }
  }

  const n = Math.min(config.concurrency, items.length);
  const all = Promise.all(Array.from({ length: n }, worker));
  let timer;
  const budget = config.replyWithinMs ?? 45_000;
  const late = await Promise.race([
    all.then(() => false),
    new Promise((resolve) => { timer = setTimeout(() => resolve(true), budget); }),
  ]);
  clearTimeout(timer);
  replied = true;
  if (late) {
    // Keep the rest running; a failure in the background is already logged per call.
    all.catch(() => {});
    for (const it of items) {
      if (!done.has(it.hash)) {
        errors.push({ hash: it.hash, error: 'still with the AI; its label will be ready in a minute', retryable: true, fatal: false, pending: true });
      }
    }
  }
  return { results: [...results], errors: [...errors] };
}
