// Classify one image file with the configured provider, without the phone.
// Usage: npm run try -- <image file> ["folder hint"]
// Uses OPENAI_API_KEY from backend/.env; one call costs a fraction of a cent.
import { readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { loadConfig } from '../src/config.js';
import { createProvider } from '../src/providers/index.js';

const [file, folder = ''] = process.argv.slice(2);
if (!file) {
  console.error('Usage: npm run try -- <image file> ["folder hint"]');
  process.exit(1);
}
if (statSync(file).size > 8 * 1024 * 1024) {
  console.error('Image is over 8 MB; send a smaller copy (the phone sends 512px thumbnails).');
  process.exit(1);
}

const config = loadConfig();
const provider = createProvider(config);
const ext = path.extname(file).toLowerCase();
const mime = ext === '.png' ? 'image/png' : ext === '.webp' ? 'image/webp' : 'image/jpeg';

const t0 = Date.now();
const out = await provider.classify({
  image: readFileSync(file),
  mime,
  hint: { bucket: folder, rel_path: folder },
});
const p = config.price;
const u = out.usage;
const cost = ((u.input_tokens - u.cached_tokens) * p.inputPerM + u.cached_tokens * p.cachedInputPerM + u.output_tokens * p.outputPerM) / 1e6;

console.log(`provider=${provider.name} model=${out.model} ${Date.now() - t0}ms`);
console.log(`top: ${out.top}`);
console.log(`caption: ${out.caption}`);
for (const [k, v] of Object.entries(out.labels).sort((a, b) => b[1] - a[1])) {
  console.log(`  ${k.padEnd(16)} ${v.toFixed(2)}`);
}
console.log(`tokens in=${u.input_tokens} (cached ${u.cached_tokens}) out=${u.output_tokens} (reasoning ${u.reasoning_tokens})  cost=$${cost.toFixed(6)}`);
