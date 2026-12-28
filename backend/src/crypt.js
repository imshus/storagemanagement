// Encrypts everything "Move to cloud" stores, before it reaches a disk or S3.
// There is one key for the server (CLOUD_KEY); every file gets a key of its own made from it.
// Whoever has the bucket or the database but not CLOUD_KEY can read neither files nor names.
// Losing CLOUD_KEY loses every file.
import { createCipheriv, createDecipheriv, hkdfSync, randomBytes } from 'node:crypto';

export const KEY_RE = /^[0-9a-f]{64}$/i;

export function createCrypt(hex) {
  const master = Buffer.from(hex, 'hex');
  const make = (salt, info, bytes) => Buffer.from(hkdfSync('sha256', master, salt, info, bytes));
  const small = make('', 'swift names and small pictures', 32);

  /**
   * AES-256-CTR for file [id] from byte [at] on, so parts can be sent and read on their own.
   * The size stays the same, and running it again gives the file back. It does not notice
   * changes by itself: the sha256 of the file does, here before "done" and again on the phone.
   */
  function file(id, at = 0) {
    const k = make(id, 'swift file', 48);
    const block = (BigInt(`0x${k.toString('hex', 32)}`) + BigInt(Math.floor(at / 16))) % (1n << 128n);
    const c = createCipheriv('aes-256-ctr', k.subarray(0, 32), Buffer.from(block.toString(16).padStart(32, '0'), 'hex'));
    c.update(Buffer.alloc(at % 16));
    return c;
  }

  /** AES-256-GCM for small things. [what] says what it is, so one cannot be put in place of another. */
  function seal(buf, what) {
    const iv = randomBytes(12);
    const c = createCipheriv('aes-256-gcm', small, iv).setAAD(Buffer.from(what));
    const body = Buffer.concat([c.update(buf), c.final()]);
    return Buffer.concat([iv, c.getAuthTag(), body]);
  }

  /** Throws when the key is another one or a byte changed. */
  function open(buf, what) {
    const d = createDecipheriv('aes-256-gcm', small, buf.subarray(0, 12), { authTagLength: 16 }).setAAD(Buffer.from(what)).setAuthTag(buf.subarray(12, 28));
    return Buffer.concat([d.update(buf.subarray(28)), d.final()]);
  }

  return {
    file, seal, open,
    sealText: (s, what) => seal(Buffer.from(s), what).toString('base64url'),
    openText: (s, what) => open(Buffer.from(s, 'base64url'), what).toString(),
  };
}
