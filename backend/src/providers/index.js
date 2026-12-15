// The one place that picks the vision provider. To add another LLM, write a
// module with the same { name, model, classify({image, mime, hint}) } shape.
import { createMockProvider } from './mock.js';
import { createOpenAIProvider } from './openai.js';

export function createProvider(config) {
  switch (config.provider) {
    case 'openai':
      return createOpenAIProvider(config.openai);
    case 'mock':
      return createMockProvider();
    default:
      throw new Error(`unknown VISION_PROVIDER "${config.provider}"`);
  }
}
