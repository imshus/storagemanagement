// Offline stand-in for the LLM: guesses from the folder name only. Lets the
// Android side be built and tested without an API key or any spend.
// Its labels are NOT trustworthy; never run a real clean on them.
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
  };
}
