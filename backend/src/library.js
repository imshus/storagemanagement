// One phone's photo library as the app's screens show it: which kind each photo is,
// which ones the clean would remove, and the device settings behind that.
// The same rules run on the phone (Engine.kt / Rules.kt); keep the two in step.
import { CATEGORIES } from './taxonomy.js';

/** Kinds the user may switch on for cleaning (Home > What to clean). */
export const TRASHABLE = ['wishes_greeting', 'god_religious', 'festival', 'meme_forward', 'screenshot', 'food', 'nature', 'other'];
/** If the AI gives one of these PROTECT_AT or more, the photo is never cleaned. */
export const PROTECTED = ['id_card', 'document', 'person_photo'];
export const PROTECT_AT = 0.5;
/** No setting can clean a photo the AI is less sure about than this. */
export const MIN_CONF_FLOOR = 0.7;

export const FREQS = ['off', 'daily', 'every_3_days', 'weekly', 'custom'];
const FREQ_DAYS = { off: 0, daily: 1, every_3_days: 3, weekly: 7 };

export const DEFAULT_SETTINGS = Object.freeze({
  kinds: ['wishes_greeting', 'god_religious'],
  min_conf: 0.9,
  test_mode: true,
  schedule: { freq: 'off', time: '02:00', first_at: null, repeat_days: 0 },
  updated_at: 0,
});

export class ValidationError extends Error {}
const bad = (msg) => { throw new ValidationError(msg); };

/** The photo's kind: its protected kind if the AI saw an ID, document or person, else its best trashable kind. */
export function kindOf(scores) {
  let prot = null;
  for (const k of PROTECTED) if ((scores[k] ?? 0) >= PROTECT_AT && (prot === null || scores[k] > scores[prot])) prot = k;
  if (prot) return { kind: prot, conf: scores[prot], protected: true };
  const best = mainKind(scores);
  return { kind: best, conf: scores[best] ?? 0, protected: false };
}

/** The photo's main cleanable kind: the trashable kind the AI scored highest (ties: screen order). */
export function mainKind(scores) {
  let best = TRASHABLE[0];
  for (const k of TRASHABLE) if ((scores[k] ?? 0) > (scores[best] ?? 0)) best = k;
  return best;
}

/**
 * The switched-on kind that would clean this photo, or null to keep it (same as Rules.match
 * on the phone). A photo counts under its main kind only, so the per-kind counts on Home
 * add up to "ready to clean".
 */
export function cleanKind(scores, settings) {
  if (PROTECTED.some((k) => (scores[k] ?? 0) >= PROTECT_AT)) return null;
  const kind = mainKind(scores);
  const floor = Math.max(settings.min_conf, MIN_CONF_FLOOR);
  return settings.kinds.includes(kind) && (scores[kind] ?? 0) >= floor ? kind : null;
}

/**
 * Home screen numbers for one device.
 * rows: [{hash, labels, caption, text}] for the device's labeled photos; kept: Set of restored hashes.
 */
export function summarize({ galleryCount, rows, kept, settings }) {
  const floor = Math.max(settings.min_conf, MIN_CONF_FLOOR);
  const byKind = Object.fromEntries([...TRASHABLE, ...PROTECTED].map((k) => [k, { photos: 0, with_text: 0, would_clean: 0 }]));
  let ready = 0;
  let withText = 0;
  const readyByKind = {};
  for (const r of rows) {
    const { kind } = kindOf(r.labels);
    const k = byKind[kind];
    k.photos++;
    if (r.text) { k.with_text++; withText++; }
    if (kept.has(r.hash)) continue;
    const isProtected = PROTECTED.some((p) => (r.labels[p] ?? 0) >= PROTECT_AT);
    // "What to clean" count: photos this switch would clean if it were on (main kind only).
    if (!isProtected) {
      const m = mainKind(r.labels);
      if ((r.labels[m] ?? 0) >= floor) byKind[m].would_clean++;
    }
    const c = cleanKind(r.labels, settings);
    if (c) { ready++; readyByKind[c] = (readyByKind[c] ?? 0) + 1; }
  }
  return {
    gallery: galleryCount,
    labeled: rows.length,
    not_labeled: Math.max(0, galleryCount - rows.length),
    with_text: withText,
    ready_to_clean: ready,
    ready_by_kind: readyByKind,
    by_kind: byKind,
    kept: kept.size,
  };
}

/** One photo row for the photo list and CSV. */
export function photoRow(r) {
  const k = kindOf(r.labels);
  return {
    hash: r.hash, kind: k.kind, conf: Math.round(k.conf * 1000) / 1000, protected: k.protected,
    caption: r.caption ?? '', text: r.text ?? '',
  };
}

export function toCsv(rows) {
  const q = (s) => `"${String(s).replace(/"/g, '""').replace(/\r?\n/g, ' ')}"`;
  const lines = ['hash,kind,confidence,protected,caption,text_in_image'];
  for (const p of rows) lines.push([p.hash, p.kind, p.conf.toFixed(2), p.protected ? 'yes' : 'no', q(p.caption), q(p.text)].join(','));
  return '﻿' + lines.join('\n') + '\n';
}

/** Checks a settings body from the app; fills in what is missing from `current`. */
export function validateSettings(body, current = DEFAULT_SETTINGS) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) bad('settings must be a JSON object');
  const out = structuredClone({ ...DEFAULT_SETTINGS, ...current });
  if (body.kinds !== undefined) {
    if (!Array.isArray(body.kinds) || !body.kinds.every((k) => TRASHABLE.includes(k))) {
      bad(`kinds must be a list of: ${TRASHABLE.join(', ')}`);
    }
    out.kinds = TRASHABLE.filter((k) => body.kinds.includes(k));
  }
  if (body.min_conf !== undefined) {
    const m = Number(body.min_conf);
    if (!(m >= MIN_CONF_FLOOR && m <= 1)) bad(`min_conf must be between ${MIN_CONF_FLOOR} and 1`);
    out.min_conf = Math.round(m * 100) / 100;
  }
  if (body.test_mode !== undefined) {
    if (typeof body.test_mode !== 'boolean') bad('test_mode must be true or false');
    out.test_mode = body.test_mode;
  }
  if (body.schedule !== undefined) {
    const s = body.schedule;
    if (!s || typeof s !== 'object') bad('schedule must be an object');
    if (!FREQS.includes(s.freq)) bad(`schedule.freq must be one of: ${FREQS.join(', ')}`);
    const time = s.time ?? '02:00';
    if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(time)) bad('schedule.time must be "HH:MM"');
    const firstAt = s.first_at == null ? null : Number(s.first_at);
    if (firstAt !== null && !(Number.isFinite(firstAt) && firstAt > 0)) bad('schedule.first_at must be a millisecond timestamp');
    let days = s.freq === 'custom' ? Number(s.repeat_days ?? 0) : FREQ_DAYS[s.freq];
    if (!(Number.isInteger(days) && days >= 0 && days <= 365)) bad('schedule.repeat_days must be 0..365');
    if (s.freq === 'custom' && firstAt === null) bad('a custom schedule needs first_at');
    out.schedule = { freq: s.freq, time, first_at: firstAt, repeat_days: days };
  }
  return out;
}

/** Clean rules (the older /v1/rules shape) for these settings. */
export function rulesFor(settings) {
  return settings.kinds.map((k) => ({ category: k, action: 'trash', min_conf: settings.min_conf }));
}

export const EVENT_TYPES = ['trash', 'delete_forever', 'restore', 'trash_deleted', 'clean_run', 'scan', 'cloud'];
const HASH_RE = /^[0-9a-f]{64}$/;

/** Checks one history event from the app (what was removed, restored or deleted, and how much). */
export function validateEvent(e) {
  if (!e || typeof e !== 'object') bad('event must be an object');
  if (!EVENT_TYPES.includes(e.type)) bad(`type must be one of: ${EVENT_TYPES.join(', ')}`);
  const int = (v, name) => {
    const n = Number(v ?? 0);
    if (!(Number.isInteger(n) && n >= 0)) bad(`${name} must be a whole number >= 0`);
    return n;
  };
  const kinds = {};
  if (e.kinds !== undefined) {
    if (typeof e.kinds !== 'object' || Array.isArray(e.kinds)) bad('kinds must be {kind: count}');
    for (const [k, v] of Object.entries(e.kinds)) {
      if (!CATEGORIES.includes(k)) bad(`kinds.${k} is not a known kind`);
      kinds[k] = int(v, `kinds.${k}`);
    }
  }
  const hashes = e.hashes ?? [];
  if (!Array.isArray(hashes) || hashes.length > 5000 || !hashes.every((h) => HASH_RE.test(h))) {
    bad('hashes must be at most 5000 lowercase sha256 hex strings');
  }
  const at = e.at == null ? Date.now() : Number(e.at);
  if (!(Number.isFinite(at) && at > 0)) bad('at must be a millisecond timestamp');
  return {
    type: e.type,
    at: Math.min(at, Date.now()),
    count: int(e.count, 'count'),
    bytes: int(e.bytes, 'bytes'),
    failed: int(e.failed, 'failed'),
    kinds,
    test_mode: e.test_mode === true,
    hashes: [...new Set(hashes)],
  };
}

/** Totals for the Trash screen over the events given. */
export function historyTotals(events) {
  const t = { trashed: 0, restored: 0, deleted_forever: 0, bytes_freed: 0, clean_runs: 0 };
  for (const e of events) {
    if (e.type === 'trash' || (e.type === 'clean_run' && !e.test_mode)) t.trashed += e.count;
    if (e.type === 'restore') t.restored += e.count;
    if (e.type === 'delete_forever' || e.type === 'trash_deleted') { t.deleted_forever += e.count; t.bytes_freed += e.bytes; }
    if (e.type === 'cloud') t.bytes_freed += e.bytes; // moved to the cloud, see cloud.js
    if (e.type === 'clean_run') t.clean_runs++;
  }
  return t;
}
