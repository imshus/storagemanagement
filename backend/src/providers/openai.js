// Vision provider backed by the OpenAI Responses API with Structured Outputs.
// The SDK retries 429 / 5xx / timeouts with backoff (maxRetries) and honours
// retry-after, so this file does not add its own retry loop.
import OpenAI from 'openai';
import { DOC_PROMPT, DOC_SCHEMA, docHint, normalizeDoc } from '../documents.js';
import { LABEL_SCHEMA, SYSTEM_PROMPT, hintText, normalize } from '../taxonomy.js';
import { ProviderError } from './errors.js';

export function createOpenAIProvider(cfg) {
  const client = new OpenAI({
    apiKey: cfg.apiKey,
    baseURL: cfg.baseURL,
    timeout: cfg.timeoutMs,
    maxRetries: cfg.maxRetries,
  });

  /** One Responses API call with a strict JSON schema; returns the parsed answer and token usage. */
  async function respond({ instructions, content, name, schema }) {
    let res;
    try {
      res = await client.responses.create({
        model: cfg.model,
        // Static instructions first so OpenAI's automatic prompt cache can reuse them.
        instructions,
        input: [{ role: 'user', content }],
        reasoning: { effort: cfg.reasoningEffort },
        max_output_tokens: cfg.maxOutputTokens,
        store: false,
        text: { format: { type: 'json_schema', name, strict: true, schema } },
      });
    } catch (err) {
      const status = err instanceof OpenAI.APIError ? err.status : undefined;
      // Bad key, no access, unknown model: every other call will fail the same way.
      const fatal = status === 401 || status === 403 || status === 404;
      throw new ProviderError(`openai: ${err.message}`, { fatal, status });
    }

    const usage = {
      input_tokens: res.usage?.input_tokens ?? 0,
      cached_tokens: res.usage?.input_tokens_details?.cached_tokens ?? 0,
      output_tokens: res.usage?.output_tokens ?? 0,
      reasoning_tokens: res.usage?.output_tokens_details?.reasoning_tokens ?? 0,
    };

    // Only the final answer holds the JSON; newer models may add "commentary" messages.
    let text = '';
    for (const item of res.output ?? []) {
      if (item.type !== 'message' || item.phase === 'commentary') continue;
      for (const part of item.content ?? []) {
        if (part.type === 'refusal') throw new ProviderError(`openai refused: ${part.refusal}`, { usage });
        if (part.type === 'output_text') text += part.text;
      }
    }
    if (res.status === 'incomplete') {
      throw new ProviderError(`openai incomplete: ${res.incomplete_details?.reason ?? 'unknown'}`, { usage });
    }
    try {
      return { parsed: JSON.parse(text), usage, model: res.model || cfg.model };
    } catch {
      throw new ProviderError('openai returned text that is not JSON', { usage });
    }
  }

  return {
    name: 'openai',
    model: cfg.model,

    async classify({ image, mime, hint }) {
      const out = await respond({
        instructions: SYSTEM_PROMPT,
        content: [
          { type: 'input_text', text: hintText(hint) },
          { type: 'input_image', image_url: `data:${mime};base64,${image.toString('base64')}`, detail: cfg.imageDetail },
        ],
        name: 'gallery_labels',
        schema: LABEL_SCHEMA,
      });
      return { ...normalize(out.parsed), usage: out.usage, model: out.model };
    },

    /** doc: {name, ext, size, pages, folder, text, truncated, locked, image (JPEG Buffer or null)} */
    async classifyDocument(doc) {
      const content = [{ type: 'input_text', text: docHint(doc) }];
      if (doc.image) {
        content.push({ type: 'input_image', image_url: `data:image/jpeg;base64,${doc.image.toString('base64')}`, detail: cfg.docImageDetail ?? 'high' });
      }
      const out = await respond({ instructions: DOC_PROMPT, content, name: 'document_label', schema: DOC_SCHEMA });
      return { ...normalizeDoc(out.parsed), usage: out.usage, model: out.model };
    },
  };
}
