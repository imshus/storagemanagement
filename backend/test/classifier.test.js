// The classifier must answer before a proxy cuts the request (nginx: 60 s), and finish
// slow images in the background so the phone can collect them with /v1/lookup.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';
import { createClassifier } from '../src/classifier.js';
import { openSqliteStore } from '../src/store/sqlite.js';
import { CATEGORIES } from '../src/taxonomy.js';

const hashOf = (s) => createHash('sha256').update(s).digest('hex');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

test('slow images come back as pending, then are saved in the background', async () => {
  const db = openSqliteStore(':memory:');
  const fast = hashOf('fast');
  const slow = hashOf('slow');
  const provider = {
    name: 'fake',
    model: 'fake-1',
    async classify({ hint }) {
      if (hint.hash === slow) await sleep(400);
      return {
        labels: Object.fromEntries(CATEGORIES.map((c) => [c, 0.1])), top: 'other', caption: hint.hash.slice(0, 4), text: '',
        usage: { input_tokens: 1, cached_tokens: 0, output_tokens: 1, reasoning_tokens: 0 }, model: 'fake-1',
      };
    },
  };
  const config = { concurrency: 2, replyWithinMs: 100, price: { inputPerM: 0, cachedInputPerM: 0, outputPerM: 0 } };
  const c = createClassifier({ db, provider, config });
  const thumb = { buf: Buffer.alloc(10), mime: 'image/jpeg' };
  const items = [{ hash: fast, bucket: 'x' }, { hash: slow, bucket: 'x' }];

  const t0 = Date.now();
  const out = await c.classifyBatch(items, new Map(items.map((i) => [i.hash, thumb])), 'dev1');
  assert.ok(Date.now() - t0 < 350, 'answered before the slow image finished');
  assert.deepEqual(out.results.map((r) => r.hash), [fast]);
  assert.equal(out.errors.length, 1);
  assert.equal(out.errors[0].hash, slow);
  assert.equal(out.errors[0].pending, true);
  assert.equal(out.errors[0].retryable, true);
  assert.equal(db.getLabel(slow), null, 'not saved yet');

  await sleep(500);
  assert.ok(db.getLabel(slow), 'saved in the background, ready for /v1/lookup');
  const again = await c.classifyBatch([items[1]], new Map([[slow, thumb]]), 'dev1');
  assert.equal(again.results[0].cached, true, 'no second model call');
  db.close();
});

test('a quick batch answers with everything, no pending errors', async () => {
  const db = openSqliteStore(':memory:');
  const provider = {
    name: 'fake', model: 'fake-1',
    async classify() {
      return {
        labels: Object.fromEntries(CATEGORIES.map((c) => [c, 0.1])), top: 'other', caption: '', text: '',
        usage: { input_tokens: 1, cached_tokens: 0, output_tokens: 1, reasoning_tokens: 0 }, model: 'fake-1',
      };
    },
  };
  const c = createClassifier({ db, provider, config: { concurrency: 4, replyWithinMs: 5000, price: { inputPerM: 0, cachedInputPerM: 0, outputPerM: 0 } } });
  const items = ['a', 'b', 'c'].map((s) => ({ hash: hashOf(s), bucket: 'x' }));
  const thumb = { buf: Buffer.alloc(10), mime: 'image/jpeg' };
  const out = await c.classifyBatch(items, new Map(items.map((i) => [i.hash, thumb])), 'dev1');
  assert.equal(out.results.length, 3);
  assert.equal(out.errors.length, 0);
  db.close();
});
