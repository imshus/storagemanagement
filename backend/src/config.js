// Reads settings from environment variables (and backend/.env if present).
// Secrets live only here, never in the repo or the APK.
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const envFile = path.join(root, '.env');
if (existsSync(envFile)) process.loadEnvFile(envFile);

function str(name, def) {
  const v = process.env[name];
  return v === undefined || v.trim() === '' ? def : v.trim();
}

function num(name, def) {
  const v = str(name, undefined);
  if (v === undefined) return def;
  const n = Number(v);
  if (!Number.isFinite(n)) throw new Error(`${name} must be a number, got "${v}"`);
  return n;
}

export function loadConfig() {
  const apiKey = str('OPENAI_API_KEY', undefined);
  const bucket = str('S3_BUCKET', undefined);
  return {
    root,
    host: str('HOST', '0.0.0.0'),
    port: num('PORT', 8787),
    // Who stands on the public pages "/" and "/privacy" (pages.js); without both there are no pages.
    pages: { developer: str('APP_DEVELOPER', undefined), email: str('APP_CONTACT_EMAIL', undefined) },
    // MongoDB when MONGO_DB_URL is set; otherwise a local SQLite file at DB_PATH.
    mongo: {
      url: str('MONGO_DB_URL', undefined),
      dbName: str('MONGO_DB_NAME', undefined), // empty: the database named in the URL
      user: str('MONGO_DB_USER', undefined), // only used when the URL has no user:password@
      password: str('MONGO_DB_PASSWORD', undefined),
      dnsServers: str('MONGO_DNS_SERVERS', '').split(',').map((s) => s.trim()).filter(Boolean),
    },
    dbPath: path.resolve(root, str('DB_PATH', 'data/sift.db')),
    // The phone must send this once to get a device token. Keeps strangers on the
    // network from spending your OpenAI credit.
    provider: str('VISION_PROVIDER', apiKey ? 'openai' : 'mock'),
    openai: {
      apiKey,
      baseURL: str('OPENAI_BASE_URL', undefined),
      model: str('OPENAI_MODEL', 'gpt-6-luna'),
      reasoningEffort: str('OPENAI_REASONING_EFFORT', 'low'),
      imageDetail: str('OPENAI_IMAGE_DETAIL', 'low'),
      // A page picture (scanned PDF with no text) must be sharp enough to read.
      docImageDetail: str('OPENAI_DOC_IMAGE_DETAIL', 'high'),
      timeoutMs: num('OPENAI_TIMEOUT_MS', 60_000),
      maxRetries: num('OPENAI_MAX_RETRIES', 4),
      maxOutputTokens: num('OPENAI_MAX_OUTPUT_TOKENS', 2_000),
    },
    // USD per 1M tokens, used for the cost log. Defaults are gpt-6-luna list prices.
    price: {
      inputPerM: num('PRICE_INPUT_PER_M', 0.10),
      cachedInputPerM: num('PRICE_CACHED_INPUT_PER_M', 0.01),
      outputPerM: num('PRICE_OUTPUT_PER_M', 0.50),
    },
    concurrency: Math.max(1, num('CLASSIFY_CONCURRENCY', 4)),
    maxBatch: 50,
    // Answer a classify call within this time, even if some images are still with the AI.
    // Proxies such as nginx cut requests at 60 s; unfinished images are finished in the
    // background and the phone picks their labels up with /v1/lookup.
    replyWithinMs: Math.max(5_000, num('CLASSIFY_REPLY_WITHIN_MS', 45_000)),
    maxThumbBytes: num('MAX_THUMB_BYTES', 1_500_000),
    // "Move to cloud": off without CLOUD_KEY and S3_BUCKET. The files go to that Amazon S3
    // bucket; CLOUD_DIR is then only where uploads are collected. Without S3_BUCKET they stay
    // in CLOUD_DIR, which needs a disk that stays and a backup.
    cloud: {
      key: str('CLOUD_KEY', undefined),
      s3: bucket && { bucket, region: str('AWS_REGION', 'ap-south-1') },
      dir: str('CLOUD_DIR', undefined) ? path.resolve(root, str('CLOUD_DIR')) : bucket && path.join(root, 'data', 'upload'), // not the temp folder: on many servers that is a small disk in memory
      quotaBytes: num('CLOUD_GB_PER_USER', 5) * 1e9,
      totalBytes: num('CLOUD_GB_TOTAL', 50) * 1e9,
      minFreeBytes: num('CLOUD_KEEP_FREE_GB', 1) * 1e9,
      maxFileBytes: Math.min(num('CLOUD_MAX_FILE_GB', 2), bucket ? 5 : Infinity) * 1e9, // S3 takes up to 5 GB at once
      // Files come in parts of this size: nginx refuses bodies over 1 MB unless told otherwise.
      chunkBytes: num('CLOUD_CHUNK_BYTES', 900_000),
    },
  };
}

export function checkConfig(config) {
  const problems = [];
  if (!['openai', 'mock'].includes(config.provider)) problems.push(`VISION_PROVIDER must be "openai" or "mock", got "${config.provider}".`);
  if (config.provider === 'openai' && !config.openai.apiKey) problems.push('OPENAI_API_KEY is required when VISION_PROVIDER=openai.');
  if (config.mongo.url && !/^mongodb(\+srv)?:\/\//.test(config.mongo.url)) problems.push('MONGO_DB_URL must start with mongodb:// or mongodb+srv://.');
  return problems;
}
