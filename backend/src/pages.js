// The two public web pages Google asks for before it opens the Google connection to everyone:
// "/" says what the app is and why it asks for Drive and Gmail, "/privacy" is PRIVACY.md.
// Both are off until APP_DEVELOPER and APP_CONTACT_EMAIL are set: a policy without a name and an address is worth nothing.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const APP = 'Swift';
const POLICY = fileURLToPath(new URL('../../PRIVACY.md', import.meta.url));

const esc = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/** Bold, code and links; addresses in brackets or alone become links too. */
function inline(s) {
  const kept = [];
  const keep = (html) => `\u0000${kept.push(html) - 1}\u0000`;
  const a = (href, text) => keep(`<a href="${esc(href)}">${esc(text)}</a>`);
  const t = s
    .replace(/`([^`]+)`/g, (_, c) => keep(`<code>${esc(c)}</code>`))
    .replace(/\[([^\]]+)\]\((https:\/\/[^)\s]+)\)/g, (_, text, href) => a(href, text))
    .replace(/https:\/\/[^\s),]+[^\s),.]/g, (href) => a(href, href))
    .replace(/[\w.+-]+@[\w-]+(\.[\w-]+)+/g, (m) => a(`mailto:${m}`, m));
  return esc(t).replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>').replace(/\u0000(\d+)\u0000/g, (_, i) => kept[i]);
}

/** The part of Markdown that PRIVACY.md uses: headings, lists and paragraphs. */
export function toHtml(md) {
  const out = [];
  let list = false;
  for (const line of md.replace(/\r/g, '').split('\n')) {
    const item = /^- (.*)/.exec(line);
    if (list && !item) { out.push('</ul>'); list = false; }
    const head = /^(#{1,3}) (.*)/.exec(line);
    if (head) out.push(`<h${head[1].length}>${inline(head[2])}</h${head[1].length}>`);
    else if (item) {
      if (!list) { out.push('<ul>'); list = true; }
      out.push(`<li>${inline(item[1])}</li>`);
    } else if (line.trim()) out.push(`<p>${inline(line.trim())}</p>`);
  }
  if (list) out.push('</ul>');
  return out.join('\n');
}

const page = (title, about, body) => `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="description" content="${esc(about)}">
<title>${esc(title)}</title>
<style>
:root { color-scheme: light dark; --bg: #f7f3ec; --card: #fffdf9; --ink: #2a2620; --muted: #6b6357; --line: #e6ddcf; --accent: #8a6420; }
@media (prefers-color-scheme: dark) { :root { --bg: #17140f; --card: #211d17; --ink: #f2ece1; --muted: #b0a695; --line: #3a342a; --accent: #e0b565; } }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--ink); font: 16px/1.6 system-ui, sans-serif; overflow-wrap: break-word; }
header, main, footer { max-width: 760px; margin: 0 auto; padding: 24px 20px; }
header { display: flex; flex-wrap: wrap; gap: 8px 20px; align-items: baseline; }
header strong { font: 700 22px/1.2 Georgia, serif; margin-right: auto; }
h1 { font: 700 34px/1.2 Georgia, serif; margin: 8px 0 12px; text-wrap: balance; }
h2 { font-size: 20px; margin: 36px 0 8px; } h3 { font-size: 17px; margin: 24px 0 8px; }
a { color: var(--accent); } li { margin: 6px 0; } code { font-size: .92em; }
.card { background: var(--card); border: 1px solid var(--line); border-radius: 18px; padding: 4px 20px; margin: 16px 0; }
footer { color: var(--muted); border-top: 1px solid var(--line); font-size: 14px; }
</style>
</head>
<body>
<header><strong>${APP}</strong><a href="/">Home</a><a href="/privacy">Privacy policy</a></header>
<main>
${body}
</main>
`;

const home = (who, mail) => page(`${APP}: clean up your phone, Google Drive and Gmail`, `${APP} is an Android app that shows what fills your phone, Google Drive and Gmail and helps you clean it up.`, `<h1>See what fills your phone, and clean it up</h1>
<p>${APP} is an app for Android phones. It shows what takes up space in your phone storage, in WhatsApp, in Google Drive and in Gmail. You choose what goes.</p>
<h2>What it does</h2>
<ul>
<li><strong>Phone:</strong> photos, videos, documents, audio and call recordings by size, kind and person. What you delete goes to a trash folder for 7 days first, unless you switch that off.</li>
<li><strong>WhatsApp:</strong> the files of every group and person in one place, the largest first.</li>
<li><strong>Automatic cleaning:</strong> good morning wishes, forwards and other kinds you choose, on a schedule you set.</li>
<li><strong>Move to cloud:</strong> files you pick are encrypted, stored in your own cloud space and taken off the phone. One tap brings them back.</li>
<li><strong>Google:</strong> large files in Drive, mails with large attachments and old promotions in Gmail.</li>
</ul>
<h2>Why ${APP} asks for your Google account</h2>
<p>Connecting is optional; the rest of the app works without it. It goes in two steps, and Google asks you at each of them.</p>
<h3>1. Connect</h3>
<div class="card">
<p>To show your email address and how full your Google storage is. Google calls this permission access to the Drive files you use with the app; ${APP} does not make or open any.</p>
</div>
<h3>2. Allow cleaning, only if you want it</h3>
<div class="card">
<h3>Google Drive</h3>
<p>To list your own files by size with their name, type and date, to move those you choose to the trash of Drive, and to restore them or delete them for good from there. ${APP} does not open your files.</p>
<h3>Gmail</h3>
<p>To find mails with large attachments and old promotions, to show their sender, subject, date, size and first words, and to move those you choose to the trash of Gmail. ${APP} does not read whole mails, never sends mail, and never deletes a mail for good.</p>
</div>
<p>Your phone talks to Google directly. Nothing from your Google account is sent to our server, to an AI or to anyone else, and file names and mails are not saved. You can disconnect in the app at any time, or at <a href="https://myaccount.google.com/connections">myaccount.google.com/connections</a>.</p>
<p>${APP}'s use of information received from Google APIs adheres to the <a href="https://developers.google.com/terms/api-services-user-data-policy">Google API Services User Data Policy</a>, including the Limited Use requirements. The <a href="/privacy">privacy policy</a> has all the details.</p>`) + foot(who, mail);

const foot = (who, mail) => `<footer>${esc(who)} · <a href="mailto:${esc(mail)}">${esc(mail)}</a> · <a href="/privacy">Privacy policy</a></footer>
</body>
</html>
`;

function bodies(developer, email) {
  const policy = readFileSync(POLICY, 'utf8').replace('[Company or developer name]', () => developer).replace('[contact email]', () => email);
  return { '/': home(developer, email), '/privacy': page(`${APP}: privacy policy`, `What the ${APP} app reads, what it sends and what is kept.`, toHtml(policy)) + foot(developer, email) };
}

/** The same pages as plain files, for a host that keeps them in a folder (GitHub Pages): the links between them are relative. */
export function staticPages({ developer, email }) {
  const html = bodies(developer, email);
  const links = (body, start, policy) => body.replaceAll('href="/privacy"', `href="${policy}"`).replaceAll('href="/"', `href="${start}"`);
  return { 'index.html': links(html['/'], './', 'privacy/'), 'privacy/index.html': links(html['/privacy'], '../', './') };
}

/** The routes of the pages; none while the name or the address is missing. */
export function createPages({ developer, email } = {}) {
  if (!developer || !email) return {};
  const html = bodies(developer, email);
  const answer = (body) => async (req, res) => {
    res.writeHead(200, {
      'content-type': 'text/html; charset=utf-8', 'content-length': Buffer.byteLength(body), 'cache-control': 'public, max-age=300',
      'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'", 'x-content-type-options': 'nosniff',
    });
    res.end(req.method === 'HEAD' ? undefined : body);
  };
  return Object.fromEntries(Object.entries(html).flatMap(([path, body]) => [[`GET ${path}`, answer(body)], [`HEAD ${path}`, answer(body)]]));
}
