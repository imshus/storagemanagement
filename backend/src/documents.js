// Documents: the phone pulls the words out of each file itself (PDF, Word, Excel,
// PowerPoint, text) with Android's built-in tools, and sends only those words (at most
// MAX_DOC_TEXT characters, long numbers masked) to the LLM, which says what kind of
// document it is. A scanned PDF with no words comes as a picture of its first page.
// The server stores only the answer (kind, title, summary), never the document text.
// Bump DOC_V when the kinds or the prompt change in a way that should re-classify.

export const DOC_V = 1;

export const DOC_KINDS = [
  'id_proof',
  'bank_finance',
  'bill_receipt',
  'tax',
  'insurance',
  'medical',
  'certificate',
  'study',
  'work',
  'legal_property',
  'travel',
  'government',
  'personal',
  'book',
  'forward_junk',
  'other_doc',
];

export const MAX_DOC_TEXT = 8000;
export const MAX_DOC_BATCH = 10;
export const MAX_DOC_IMAGE_BYTES = 400_000;

export const DOC_PROMPT = `You sort documents found on a personal Android phone in India (PDF, Word, Excel, PowerPoint, text files), so the owner can find important papers and clear out junk. You get the file name, its type and size, and either the words in the document (possibly cut short, long numbers masked as X) or a picture of its first page.

Return:
- kind: the single best kind from the list below.
- confidence: 0 to 1, how sure you are of that kind.
- title: a short English title for the document (at most 8 words), for example "SBI account statement, March 2026" or "Aadhaar card". Use the names, dates and issuers you can see; do not invent them.
- summary: one or two short English sentences on what the document is and what it is for (at most 40 words). Do not copy ID, account or card numbers into it.
- language: the main language of the document, in English (for example "English", "Hindi", "Hindi and English").
- important: true if it is a personal record the owner would want to keep (IDs, bank, tax, insurance, medical, certificates, legal or property papers, tickets for future travel, work papers, bills they may need).
- sensitive: true if it holds private details (ID numbers, bank or card details, medical information, addresses, phone numbers of the owner).
- junk: 0 to 1, how likely the owner can delete it without losing anything: forwarded WhatsApp PDFs, ads, flyers, spam, greetings, duplicate downloads, empty or broken files, old app logs.

Kinds:
- id_proof: Aadhaar, PAN, passport, driving licence, voter ID, ration card, student or employee ID.
- bank_finance: bank statements, passbooks, cheques, loan or EMI papers, credit card statements, investment, mutual fund or share papers, UPI or payment reports.
- bill_receipt: bills, invoices, receipts, payment confirmations, utility bills (electricity, water, gas, phone, internet), shopping orders.
- tax: income tax returns, Form 16, TDS, GST, tax notices or challans.
- insurance: insurance policies, premium receipts, claim papers (health, life, vehicle).
- medical: prescriptions, lab and test reports, discharge summaries, hospital bills, vaccination records.
- certificate: marksheets, degree or school certificates, admit cards, result sheets, award or course certificates.
- study: books chapters, notes, question papers, assignments, syllabus, study material.
- work: resumes, offer or appointment letters, salary slips, office reports, presentations, spreadsheets for work.
- legal_property: agreements, rent or lease papers, property and land records, court papers, affidavits, wills, vehicle papers (RC).
- travel: train, flight or bus tickets, boarding passes, hotel bookings, visas, itineraries.
- government: government forms, applications, notices, scheme papers, letters from offices.
- personal: personal letters, notes, lists, diaries, wedding cards and other private papers.
- book: e-books, novels, magazines, newspapers, religious texts, manuals.
- forward_junk: forwarded messages and PDFs, ads, flyers, promotions, spam, greeting files, jokes.
- other_doc: nothing above fits well.

Rules:
- Judge from the content first; the file name is only a hint.
- When the text is empty or unreadable, judge from the picture or the file name, and keep confidence low.
- The owner must never lose real IDs or records: if a document could plausibly be id_proof, bank_finance, tax, insurance, medical, certificate or legal_property, mark it important and keep junk at or below 0.2.`;

export const DOC_SCHEMA = {
  type: 'object',
  properties: {
    kind: { type: 'string', enum: DOC_KINDS },
    confidence: { type: 'number', description: 'From 0 to 1.' },
    title: { type: 'string', description: 'Short English title, at most 8 words.' },
    summary: { type: 'string', description: 'One or two short English sentences, at most 40 words.' },
    language: { type: 'string', description: 'Main language of the document.' },
    important: { type: 'boolean' },
    sensitive: { type: 'boolean' },
    junk: { type: 'number', description: 'From 0 to 1: how safe it is to delete.' },
  },
  required: ['kind', 'confidence', 'title', 'summary', 'language', 'important', 'sensitive', 'junk'],
  additionalProperties: false,
};

/** The words sent next to the document. Everything here comes from the phone, so it is cut to size. */
export function docHint(d) {
  const lines = [
    `File name: ${d.name}`,
    `Type: ${d.ext || 'unknown'}${d.pages ? `, ${d.pages} pages` : ''}${d.size ? `, ${Math.round(d.size / 1024)} KB` : ''}`,
    `Folder: ${d.folder || 'unknown'}`,
  ];
  if (d.locked) lines.push('The file is password protected: only its name is known.');
  if (d.text) {
    lines.push(`Text from the document${d.truncated ? ' (cut short)' : ''}:`, '"""', d.text, '"""');
  } else if (d.image) {
    lines.push('No text could be read from the file; the picture is its first page.');
  } else if (!d.locked) {
    lines.push('No text could be read from the file.');
  }
  lines.push('Sort this document.');
  return lines.join('\n');
}

const clamp01 = (v) => {
  const n = Number(v);
  return Number.isFinite(n) ? Math.round(Math.min(1, Math.max(0, n)) * 1000) / 1000 : 0;
};

/** Clamps the model's answer so stored document labels are always well formed. */
export function normalizeDoc(raw) {
  if (!raw || typeof raw !== 'object') throw new Error('model output is not a JSON object');
  const kind = DOC_KINDS.includes(raw.kind) ? raw.kind : 'other_doc';
  const important = Boolean(raw.important);
  let junk = clamp01(raw.junk);
  // Records are never offered for cleaning, whatever the model said about junk.
  if (important) junk = Math.min(junk, 0.2);
  return {
    kind,
    confidence: clamp01(raw.confidence),
    title: String(raw.title ?? '').replace(/\s+/g, ' ').trim().slice(0, 120),
    summary: String(raw.summary ?? '').replace(/\s+/g, ' ').trim().slice(0, 400),
    language: String(raw.language ?? '').trim().slice(0, 40),
    important,
    sensitive: Boolean(raw.sensitive),
    junk,
  };
}

const HASH_RE = /^[0-9a-f]{64}$/;
const B64_RE = /^[A-Za-z0-9+/]+={0,2}$/;

export class DocError extends Error {}

/**
 * Checks a classify body {docs:[{hash, name, ext, size, pages, folder, text, truncated,
 * locked, image}]}. image is a base64 JPEG of the first page (only when there is no text).
 */
export function validateDocs(body) {
  const docs = body?.docs;
  if (!Array.isArray(docs) || docs.length === 0) throw new DocError('"docs" must be a non-empty array');
  if (docs.length > MAX_DOC_BATCH) throw new DocError(`at most ${MAX_DOC_BATCH} documents per call`);
  const seen = new Set();
  return docs.map((d, i) => {
    if (!d || typeof d !== 'object' || !HASH_RE.test(d.hash ?? '')) throw new DocError(`docs[${i}].hash must be a lowercase sha256 hex string`);
    if (seen.has(d.hash)) throw new DocError(`docs[${i}].hash is repeated`);
    seen.add(d.hash);
    const n = (v) => (Number.isFinite(Number(v)) && Number(v) >= 0 ? Math.floor(Number(v)) : 0);
    let text = String(d.text ?? '').replace(/\u0000/g, '').trim();
    let truncated = Boolean(d.truncated);
    if (text.length > MAX_DOC_TEXT) {
      text = text.slice(0, MAX_DOC_TEXT);
      truncated = true;
    }
    let image = null;
    if (d.image != null && d.image !== '') {
      const b64 = String(d.image);
      if (!B64_RE.test(b64)) throw new DocError(`docs[${i}].image must be base64`);
      image = Buffer.from(b64, 'base64');
      const jpeg = image.length > 3 && image[0] === 0xff && image[1] === 0xd8 && image[2] === 0xff;
      if (!jpeg || image.length > MAX_DOC_IMAGE_BYTES) throw new DocError(`docs[${i}].image must be a JPEG under ${MAX_DOC_IMAGE_BYTES} bytes`);
    }
    return {
      hash: d.hash,
      name: String(d.name ?? '').slice(0, 200),
      ext: String(d.ext ?? '').toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 10),
      folder: String(d.folder ?? '').slice(0, 200),
      size: n(d.size),
      pages: n(d.pages),
      text,
      truncated,
      locked: Boolean(d.locked),
      image,
    };
  });
}

/** What the phone gets back for a document. */
export function docOut(l) {
  return {
    hash: l.hash, kind: l.kind, confidence: l.confidence, title: l.title, summary: l.summary,
    language: l.language, important: l.important, sensitive: l.sensitive, junk: l.junk,
    source: l.source, model: l.model, doc_v: l.doc_v,
  };
}
