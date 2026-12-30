// Writes the home page and the privacy policy as plain files, for a host such as GitHub Pages.
// APP_DEVELOPER=... APP_CONTACT_EMAIL=... npm run static-pages -- <folder>
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { staticPages } from '../src/pages.js';

const [folder] = process.argv.slice(2);
const { APP_DEVELOPER: developer, APP_CONTACT_EMAIL: email } = process.env;
if (!folder || !developer || !email) {
  console.error('Set APP_DEVELOPER and APP_CONTACT_EMAIL, and name a folder: npm run static-pages -- <folder>');
  process.exit(1);
}
for (const [name, body] of Object.entries({ ...staticPages({ developer, email }), '.nojekyll': '' })) {
  mkdirSync(dirname(join(folder, name)), { recursive: true });
  writeFileSync(join(folder, name), body);
  console.log(join(folder, name));
}
