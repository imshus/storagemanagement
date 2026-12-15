// Picks the store: MongoDB when MONGO_DB_URL is set, otherwise a local SQLite file.
import { openMongoStore } from './mongo.js';
import { openSqliteStore } from './sqlite.js';

export async function openStore(config, { log = console.log } = {}) {
  if (config.mongo?.url) return openMongoStore(config.mongo, { log });
  return openSqliteStore(config.dbPath);
}
