// Where the files of "Move to cloud" lie: an Amazon S3 bucket (S3_BUCKET) or a folder of this
// server (CLOUD_DIR). Both only ever see encrypted bytes (crypt.js).
//
//   put(key, from, size, sha256)  stores the local file [from]; returns only once the stored copy has this sha256
//   same(key, size, sha256)       is it still there, with this content?
//   size(key)                     bytes, -1 if it is not there
//   read(key, start, end)         a stream; null if it is not there
//   write(key, buf), get(key)     small things in one go; get gives null if it is not there
//   remove(keys), removeAll(prefix)
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import fs from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { DeleteObjectsCommand, GetObjectCommand, HeadObjectCommand, ListObjectsV2Command, PutObjectCommand, S3Client } from '@aws-sdk/client-s3';

/** Something in the settings has to be put right. The text is shown in the log and in /health, so no keys in it. */
export class Problem extends Error {}

export async function sizeOf(p) {
  try { return (await fs.stat(p)).size; } catch (e) { if (e.code === 'ENOENT') return -1; throw e; }
}

function diskStorage(dir) {
  const at = (key) => path.join(dir, key);
  const there = async (job) => { try { return await job(); } catch (e) { if (e.code === 'ENOENT') return null; throw e; } };
  return {
    name: 'disk',
    explain: (e) => `CLOUD_DIR cannot be used (${e.code ?? e.message})`,
    async put(key, from) { // cloud.js has just read [from] and found it right; it only gets its name
      const h = await fs.open(from, 'r+');
      try { await h.sync(); } finally { await h.close(); }
      await fs.mkdir(path.dirname(at(key)), { recursive: true, mode: 0o700 });
      await fs.rename(from, at(key));
      if (process.platform !== 'win32') { // the new name must survive a power cut too
        const d = await fs.open(path.dirname(at(key)));
        try { await d.sync(); } finally { await d.close(); }
      }
    },
    async same(key, size, sha256) {
      if ((await sizeOf(at(key))) !== size) return false;
      const h = createHash('sha256');
      for await (const b of createReadStream(at(key), { highWaterMark: 1 << 20 })) h.update(b);
      return h.digest('hex') === sha256;
    },
    size: (key) => sizeOf(at(key)),
    read: (key, start, end) => there(async () => (await fs.open(at(key))).createReadStream({ start, end })),
    async write(key, buf) {
      await fs.mkdir(path.dirname(at(key)), { recursive: true, mode: 0o700 });
      await fs.writeFile(at(key), buf, { mode: 0o600 });
    },
    get: (key) => there(() => fs.readFile(at(key))),
    async remove(keys) { for (const k of keys) await fs.rm(at(k), { force: true }); },
    removeAll: (prefix) => fs.rm(at(prefix), { recursive: true, force: true }),
  };
}

const PREFIX = 'swift/';
const status = (e) => e.$metadata?.httpStatusCode;
const missing = (e) => e.name === 'NoSuchKey' || e.name === 'NotFound';

/** What to change when S3 says no. */
function explainS3(e) {
  if (e.name === 'CredentialsProviderError') return 'AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY are not set';
  if (e.name === 'InvalidAccessKeyId') return 'AWS does not know this AWS_ACCESS_KEY_ID';
  if (e.name === 'SignatureDoesNotMatch') return 'AWS_SECRET_ACCESS_KEY does not belong to AWS_ACCESS_KEY_ID';
  if (e.name === 'NoSuchBucket') return 'There is no bucket with the name in S3_BUCKET';
  if (e.name === 'PermanentRedirect' || e.name === 'AuthorizationHeaderMalformed' || status(e) === 301) return 'AWS_REGION is not the region of the bucket';
  if (status(e) === 403) return 'The AWS user may not use this bucket. It needs the policy from DEPLOY.md';
  return `S3 cannot be reached (${e.name})`;
}

function s3Storage({ bucket, region, endpoint, credentials }) {
  // Keys: AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY, or the role of the machine on AWS; the library finds them itself.
  const s3 = new S3Client({
    region, endpoint, credentials, forcePathStyle: Boolean(endpoint), maxAttempts: 4,
    requestHandler: { connectionTimeout: 10_000, socketTimeout: 60_000 },
    responseChecksumValidation: 'WHEN_REQUIRED', // the phone checks the sha256 of the whole file
  });
  const at = (key) => ({ Bucket: bucket, Key: PREFIX + key });
  const kept = { StorageClass: 'STANDARD', ServerSideEncryption: 'AES256', ContentType: 'application/octet-stream' };
  const there = async (job, none) => { try { return await job(); } catch (e) { if (missing(e)) return none; throw e; } };
  const head = (key) => there(() => s3.send(new HeadObjectCommand({ ...at(key), ChecksumMode: 'ENABLED' })), null);

  async function same(key, size, sha256) {
    const h = await head(key);
    return h !== null && h.ContentLength === size && h.ChecksumSHA256 === Buffer.from(sha256, 'hex').toString('base64');
  }

  async function drop(names) {
    const r = await s3.send(new DeleteObjectsCommand({ Bucket: bucket, Delete: { Quiet: true, Objects: names.map((Key) => ({ Key })) } }));
    if (r.Errors?.length) throw Object.assign(new Error('S3 did not delete everything'), { name: r.Errors[0].Code ?? 'DeleteFailed', $metadata: { httpStatusCode: r.Errors[0].Code === 'AccessDenied' ? 403 : 500 } });
  }

  return {
    name: 's3',
    explain: explainS3,
    async put(key, from, size, sha256) {
      for (let n = 1; ; n++) {
        const body = createReadStream(from, { highWaterMark: 1 << 18 });
        try {
          // S3 works out the sha256 of what arrives and refuses it when it is not this one.
          await s3.send(new PutObjectCommand({ ...at(key), ...kept, Body: body, ContentLength: size, ChecksumSHA256: Buffer.from(sha256, 'hex').toString('base64') }));
          break;
        } catch (e) {
          // The library cannot send a stream twice, so trying again is done here.
          if (n === 3 || (status(e) && status(e) < 500 && status(e) !== 429)) throw e;
          await sleep(n * 1000);
        } finally { body.destroy(); }
      }
      if (!(await same(key, size, sha256))) throw new Error('S3 does not confirm the sha256');
    },
    same,
    size: async (key) => (await head(key))?.ContentLength ?? -1,
    read: (key, start, end) => there(async () => (await s3.send(new GetObjectCommand({ ...at(key), Range: `bytes=${start}-${end}` }))).Body, null),
    write: async (key, buf) => { await s3.send(new PutObjectCommand({ ...at(key), ...kept, Body: buf })); },
    get: (key) => there(async () => Buffer.from(await (await s3.send(new GetObjectCommand(at(key)))).Body.transformToByteArray()), null),
    remove: (keys) => drop(keys.map((k) => PREFIX + k)),
    async removeAll(prefix) {
      for (;;) {
        const l = await s3.send(new ListObjectsV2Command({ Bucket: bucket, Prefix: PREFIX + prefix }));
        if (!l.Contents?.length) return;
        await drop(l.Contents.map((o) => o.Key));
      }
    },
  };
}

export const createStorage = (c) => (c.s3 ? s3Storage(c.s3) : diskStorage(c.dir));

/**
 * Can files be stored, read and deleted, and is this the key they were stored with? Throws what is wrong.
 * [known]: how many files the database says are stored here. [mark]: leave the mark of the key in a new place.
 */
export async function checkStorage(store, crypt, { known = 0, mark = true } = {}) {
  const seen = await store.get('key-check');
  if (seen) {
    try { crypt.open(seen, 'key-check'); } catch { throw new Problem('CLOUD_KEY is not the key the stored files were encrypted with. Put the old key back'); }
  } else if (known > 0) {
    throw new Problem(`The database knows ${known} stored files, but this ${store.name === 's3' ? 'bucket' : 'folder'} is a new one. Put the old setting back, or move the files first`);
  } else if (mark) {
    await store.write('key-check', crypt.seal(Buffer.from('swift'), 'key-check'));
  }
  await store.remove(['delete-check']); // nothing has this name; it only shows that deleting is allowed
  return Boolean(seen);
}
