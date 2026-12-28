// Does "Move to cloud" work with the settings in backend/.env? Stores a 1 MB test file encrypted,
// reads it back, deletes it, and says what is wrong if something is. Shows no keys.
// Usage: npm run check-cloud
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { mkdirSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { diskFull } from '../src/cloud.js';
import { loadConfig } from '../src/config.js';
import { createCrypt, KEY_RE } from '../src/crypt.js';
import { checkStorage, createStorage, Problem } from '../src/storage.js';

const c = loadConfig().cloud;
const stop = (text) => { console.error(`NOT READY: ${text}`); process.exit(1); };
if (!c.dir) stop('S3_BUCKET is empty in backend/.env');
if (!KEY_RE.test(c.key ?? '')) stop(c.key ? 'CLOUD_KEY must be 64 characters, 0-9 and a-f' : 'CLOUD_KEY is empty. Make one with: npm run cloud-key');

const crypt = createCrypt(c.key);
const store = createStorage(c);
const id = randomUUID();
const key = `check/${id}.bin`;
const file = path.join(c.dir, `${id}.check`);
const plain = randomBytes(1_000_000);
try {
  console.log(`Storage: ${c.s3 ? `Amazon S3, bucket ${c.s3.bucket}, region ${c.s3.region}` : c.dir}`);
  mkdirSync(c.dir, { recursive: true, mode: 0o700 });
  const full = await diskFull(c);
  if (full) throw new Problem(`No file can be stored: ${full}. Set CLOUD_DIR to a folder on a larger disk`);
  const used = await checkStorage(store, crypt, { mark: false });
  console.log(used ? '1. CLOUD_KEY is the one the stored files were encrypted with' : '1. Reached. Nothing is stored here yet');
  const enc = crypt.file(id).update(plain);
  writeFileSync(file, enc, { mode: 0o600 });
  await store.put(key, file, enc.length, createHash('sha256').update(enc).digest('hex'));
  console.log('2. A test file is stored, encrypted, and its SHA-256 is confirmed');
  const back = [];
  for await (const b of await store.read(key, 500_001, plain.length - 1)) back.push(b);
  if (!crypt.file(id, 500_001).update(Buffer.concat(back)).equals(plain.subarray(500_001))) throw new Problem('The test file came back different');
  console.log('3. It comes back the same');
  await store.remove([key]);
  if ((await store.size(key)) !== -1) throw new Problem('The test file could not be deleted');
  console.log('4. It is deleted again\nREADY: start the server with these settings.');
} catch (e) {
  await store.remove([key]).catch(() => {});
  process.exitCode = 1;
  console.error(`NOT READY: ${e instanceof Problem ? e.message : store.explain(e)}`);
} finally {
  rmSync(file, { force: true });
}
