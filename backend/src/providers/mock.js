// Offline stand-in for the LLM: guesses from the folder name only. Lets the
// Android side be built and tested without an API key or any spend.
// Its labels are NOT trustworthy; never run a real clean on them.
import { normalizeDoc } from '../documents.js';
import { CATEGORIES } from '../taxonomy.js';

export function createMockProvider() {
  return {
    name: 'mock',
    model: 'mock-folder-guess',

    async classify({ hint }) {
      const where = `${hint.bucket ?? ''} ${hint.rel_path ?? ''}`.toLowerCase();
      const labels = Object.fromEntries(CATEGORIES.map((c) => [c, 0.05]));
      let top = 'other';
      if (where.includes('screenshot')) top = 'screenshot';
      else if (where.includes('whatsapp')) top = 'meme_forward';
      else if (where.includes('camera') || where.includes('dcim')) top = 'person_photo';
      labels[top] = 0.6;
      return {
        labels,
        top,
        caption: `mock label from folder "${hint.bucket ?? ''}"`,
        text: '',
        usage: { input_tokens: 0, cached_tokens: 0, output_tokens: 0, reasoning_tokens: 0 },
        model: 'mock-folder-guess',
      };
    },
    /** Guesses a document's kind from words in its name and text. */
    async classifyDocument(doc) {
      const where = `${doc.name ?? ''} ${doc.text ?? ''}`.toLowerCase();
      const guess = [
        ['id_proof', /aadhaar|aadhar|pan card|passport|licen[cs]e|voter/],
        ['bank_finance', /bank|statement|passbook|loan|emi/],
        ['bill_receipt', /bill|invoice|receipt|order/],
        ['tax', /income tax|itr|form ?16|gst/],
        ['insurance', /insurance|policy|premium/],
        ['medical', /prescription|report|hospital|lab test/],
        ['certificate', /marksheet|certificate|admit card|result/],
        ['travel', /ticket|pnr|boarding|booking/],
        ['forward_junk', /forward|good morning|offer|sale|whatsapp/],
      ].find(([, re]) => re.test(where));
      const kind = guess ? guess[0] : 'other_doc';
      const important = !['forward_junk', 'other_doc'].includes(kind);
      return {
        ...normalizeDoc({
          kind,
          confidence: guess ? 0.6 : 0.2,
          title: `mock: ${String(doc.name ?? '').slice(0, 60)}`,
          summary: `mock label from the file name and ${doc.text ? 'its text' : doc.image ? 'a page picture' : 'nothing else'}`,
          language: 'English',
          important,
          sensitive: kind === 'id_proof' || kind === 'bank_finance',
          junk: kind === 'forward_junk' ? 0.8 : 0.1,
        }),
        usage: { input_tokens: 0, cached_tokens: 0, output_tokens: 0, reasoning_tokens: 0 },
        model: 'mock-folder-guess',
      };
    },
  };
}
