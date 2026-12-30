// The public pages: off without a name and an address, otherwise complete and without placeholders.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createPages, staticPages, toHtml } from '../src/pages.js';

async function get(pages, route) {
  const out = {};
  await pages[route]({ method: route.split(' ')[0] }, { writeHead: (status, headers) => Object.assign(out, { status, headers }), end: (body) => { out.body = body; } });
  return out;
}
const on = () => createPages({ developer: 'Example & Sons $& Ltd', email: 'help@example.com' });

test('off until both the name and the address are set', () => {
  assert.deepEqual(createPages(), {});
  assert.deepEqual(createPages({ developer: 'Example' }), {});
  assert.deepEqual(createPages({ email: 'help@example.com' }), {});
});

test('the home page says what the app is, why it asks for Google data, and links the policy', async () => {
  const r = await get(on(), 'GET /');
  assert.equal(r.status, 200);
  assert.match(r.headers['content-type'], /^text\/html/);
  assert.equal(r.headers['content-length'], Buffer.byteLength(r.body));
  for (const want of ['Google Drive', 'Gmail', '1. Connect', '2. Allow cleaning', 'Limited Use', 'href="/privacy"', 'mailto:help@example.com', 'Example &amp; Sons $&amp; Ltd']) assert.ok(r.body.includes(want), want);
});

test('the policy is PRIVACY.md, with the name and address filled in', async () => {
  const r = await get(on(), 'GET /privacy');
  assert.ok(!/\[(Company|contact)/.test(r.body), 'a placeholder is left');
  assert.ok(!r.body.includes('**') && !r.body.includes('\u0000') && !/^(#|- )/m.test(r.body), 'Markdown is left');
  for (const want of ['<strong>Developer:</strong> Example &amp; Sons $&amp; Ltd', '<h2>Google account (optional)</h2>', 'https://developers.google.com/terms/api-services-user-data-policy']) assert.ok(r.body.includes(want), want);
  assert.equal((r.body.match(/<ul>/g) ?? []).length, (r.body.match(/<\/ul>/g) ?? []).length);
});

test('as plain files the pages are the same, and their links work in any folder', async () => {
  const files = staticPages({ developer: 'Example & Sons $& Ltd', email: 'help@example.com' });
  assert.deepEqual(Object.keys(files), ['index.html', 'privacy/index.html']);
  for (const body of Object.values(files)) assert.ok(!/href="\//.test(body), 'a link to the top of the host is left');
  assert.ok(files['index.html'].includes('href="privacy/"') && files['privacy/index.html'].includes('href="../"'));
  const words = (html) => html.replace(/<[^>]+>/g, '');
  assert.equal(words(files['index.html']), words((await get(on(), 'GET /')).body));
  assert.equal(words(files['privacy/index.html']), words((await get(on(), 'GET /privacy')).body));
});

test('HEAD answers without a body', async () => {
  const r = await get(on(), 'HEAD /privacy');
  assert.equal(r.status, 200);
  assert.equal(r.body, undefined);
});

test('text cannot become HTML; links stay whole', () => {
  assert.equal(toHtml('a <b> & `x<y>`'), '<p>a &lt;b&gt; &amp; <code>x&lt;y&gt;</code></p>');
  assert.equal(toHtml('see (https://a.example/x), [b](https://b.example/y).'), '<p>see (<a href="https://a.example/x">https://a.example/x</a>), <a href="https://b.example/y">b</a>.</p>');
  assert.equal(toHtml('- one\n- **two**\n\nend'), '<ul>\n<li>one</li>\n<li><strong>two</strong></li>\n</ul>\n<p>end</p>');
});
