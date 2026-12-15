// Taxonomy v1: one model call returns a confidence for every tag, so adding a
// new clean rule later never needs a re-run. Bump TAXONOMY_V when the list or
// the prompt changes in a way that should re-classify old images.

export const TAXONOMY_V = 1;

export const CATEGORIES = [
  'wishes_greeting',
  'god_religious',
  'festival',
  'document',
  'id_card',
  'screenshot',
  'person_photo',
  'food',
  'nature',
  'meme_forward',
  'other',
];

export const SYSTEM_PROMPT = `You label images from a personal Android phone gallery in India, so the owner can clear out forwarded clutter. You get one small thumbnail plus the folder it came from.

Return:
- caption: one short English line (at most 15 words) saying what the image shows.
- text: the readable text in the image (OCR), copied as written, in its own language and script (Hindi, English, etc.), lines joined with " / ", at most 300 characters. Empty string if there is no readable text.
- labels: for EVERY category, an independent confidence from 0 to 1 that it applies. Several can be high at once; they do not need to add up to 1.
- top: the single best category.

Categories:
- wishes_greeting: a made or forwarded greeting graphic: "Good morning", "Good night", "Suprabhat", birthday or anniversary wishes, "Happy <day>", quote cards with flowers, sunrises, tea cups or babies, often with text in Hindi, English or another Indian language.
- god_religious: deities, saints, gurus, temples, idols, religious symbols or scripture of any religion (for example Hindu gods, Sai Baba, Jesus, Guru Nanak, Islamic calligraphy, Buddha), as artwork, posters or photos.
- festival: festival greetings, graphics or decorations (Diwali, Holi, Eid, Christmas, Navratri, Raksha Bandhan, Independence Day and so on).
- document: a photo or scan of paper: bills, receipts, forms, letters, notes, certificates, prescriptions, bank or school papers.
- id_card: identity and payment cards: Aadhaar, PAN, driving licence, passport, voter ID, ATM or credit card, student or employee ID.
- screenshot: a capture of a phone or computer screen (status bar, app UI, chat, web page).
- person_photo: a real camera photo where real people are the subject (selfies, family, friends, events). Not models or cartoons inside a greeting graphic.
- food: food or drink is the main subject.
- nature: a real photo of landscape, plants, sky or animals, with no greeting text on it.
- meme_forward: jokes, memes, viral, motivational, news or political forwards, edited images with captions made for sharing.
- other: nothing above fits well.

Rules:
- Judge from the image itself. The folder is only a hint: WhatsApp folders hold both forwards and real family photos.
- A festival greeting that shows a god can be high on wishes_greeting, god_religious and festival together.
- When unsure, use middle values (0.3 to 0.6) instead of guessing high.
- The owner must never lose real IDs, documents or personal photos: if an image could plausibly be id_card, document or person_photo, give that category at least 0.5.`;

export const LABEL_SCHEMA = {
  type: 'object',
  properties: {
    caption: { type: 'string', description: 'One short English line describing the image.' },
    text: { type: 'string', description: 'Readable text in the image (OCR), at most 300 characters; empty if none.' },
    labels: {
      type: 'object',
      properties: Object.fromEntries(
        CATEGORIES.map((c) => [c, { type: 'number', description: 'Confidence from 0 to 1.' }]),
      ),
      required: CATEGORIES,
      additionalProperties: false,
    },
    top: { type: 'string', enum: CATEGORIES },
  },
  required: ['caption', 'text', 'labels', 'top'],
  additionalProperties: false,
};

/** Folder and size hint sent next to the image. Truncated: it comes from the phone. */
export function hintText(item) {
  const folder = `${item.bucket ?? ''} (${item.rel_path ?? ''})`.slice(0, 200);
  const size = item.width && item.height ? `${item.width}x${item.height}` : 'unknown';
  return `Folder: ${folder}. Original size: ${size}. Label this image.`;
}

/** Clamps and rounds the model's answer so stored labels are always well formed. */
export function normalize(raw) {
  if (!raw || typeof raw !== 'object') throw new Error('model output is not a JSON object');
  const labels = {};
  for (const c of CATEGORIES) {
    const v = Number(raw.labels?.[c]);
    labels[c] = Number.isFinite(v) ? Math.round(Math.min(1, Math.max(0, v)) * 1000) / 1000 : 0;
  }
  const top = CATEGORIES.includes(raw.top)
    ? raw.top
    : CATEGORIES.reduce((best, c) => (labels[c] > labels[best] ? c : best), 'other');
  const caption = String(raw.caption ?? '').trim().slice(0, 200);
  const text = String(raw.text ?? '').replace(/\s+/g, ' ').trim().slice(0, 500);
  return { labels, top, caption, text };
}
