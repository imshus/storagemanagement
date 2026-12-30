# Sift backend (Node.js + OpenAI)

The server side of Sift; the Android app is in `../frontend`. The original brief is `HANDOFF-BACKEND.md` in this folder.

Classifies gallery thumbnails with an LLM (OpenAI `gpt-6-luna` by default) and stores the labels and clean rules. The phone hashes images, uploads 512px thumbnails only for images the server has never seen, and does all moving and deleting itself. No images are stored on the server.

## Run it

Needs Node.js 22.13 or newer (Node 24 tested).

```powershell
cd backend
npm install
copy .env.example .env
```

Edit `.env`: set `OPENAI_API_KEY`. Then:

```powershell
npm start
```

Data goes to **MongoDB** when `MONGO_DB_URL` is set (collections `devices`, `labels`, `rules`, `llm_calls` in the database named in the URL), otherwise to a local SQLite file (`data/sift.db`). The start line shows which one: `store=mongo db=sift_db`. In MongoDB Atlas, allow this PC's IP under Network Access.

It listens on `0.0.0.0:8787`. On the phone, the server URL is your PC's Wi-Fi address, for example `http://192.168.1.10:8787` (find it with `ipconfig`, "IPv4 Address"). Allow Node.js through Windows Firewall when Windows asks, or the phone cannot connect.

Without `OPENAI_API_KEY` the server starts with the **mock** provider, which only guesses from folder names. It is there to test the phone; never clean on mock labels.

## Localhost (this PC only)

```powershell
npm run local
```

Listens on `http://localhost:8787` only; no other device on the network can reach it. `npm run dev` is the same, and also restarts on code changes. `npm start` is the network/production mode (Render uses it).

There is no pair code: any app that can reach the server can register and gets its own device token, which it sends with every later request.

Reaching it from Android:
- Emulator: server URL `http://10.0.2.2:8787`.
- Phone on USB: `adb reverse tcp:8787 tcp:8787`, then server URL `http://localhost:8787` on the phone.

Check it in a browser: http://localhost:8787/health

## Try the LLM on one image

```powershell
npm run try -- C:\path\to\photo.jpg "WhatsApp Images"
```

Prints the labels, the caption, the tokens and the cost of that one call.

## Test

```powershell
npm test
```

Runs the whole API with the mock provider on SQLite, and the real OpenAI SDK against a local fake OpenAI server (checks the exact request and the answer handling). No API key or money needed.

To also run the API tests on your MongoDB: `$env:MONGO_TEST = "1"; npm test`. They use a throwaway database `sift_test_<random>` on `MONGO_DB_URL` and drop it at the end; `sift_db` is never touched.

## API

All `/v1` calls except register need `Authorization: Bearer <token>`.

| Call | What it does |
|---|---|
| `GET /health` | Provider, model, taxonomy version, category list |
| `POST /v1/devices/register` `{name, install_id?}` | Returns `{device_id, token, restored}`. Open: no code needed. With the same `install_id` (the app sends a hash of the Android ID) a reinstalled app gets its old device back, with its settings and history, and a new token; the old token stops working |
| `POST /v1/lookup` `{hashes:[...]}` | `{known:{hash:{labels,top,caption,text,model,taxonomy_v}}, unknown:[...]}`, up to 5000 hashes |
| `POST /v1/classify` multipart | Field `items` = JSON `[{hash,bucket,rel_path,size,width,height}]`, plus one JPEG/PNG/WEBP per item in a field named by its hash. Max 50. Returns `{results:[...], errors:[{hash,error,retryable,fatal}]}`. Never calls the LLM twice for the same hash |
| `GET /v1/labels?since=<ms>` | Labels changed after a timestamp, 2000 per page (`next_since`, `more`) |
| `GET /v1/stats` | Calls, tokens and dollars spent, per model |

### Public pages
`GET /` says what the app is and why it asks for Google Drive and Gmail; `GET /privacy` is [PRIVACY.md](../PRIVACY.md) as a web page. Google wants both, on a domain of your own, before it opens the Google connection to everyone. They are off (404) until `APP_DEVELOPER` and `APP_CONTACT_EMAIL` are in `.env`; both values are shown to everyone. Until the live server serves them, copies are on GitHub Pages (branch `gh-pages`): with the same two values set, `npm run static-pages -- <folder>` writes them. Make them again whenever `PRIVACY.md` or `src/pages.js` changes.

### Calls behind the app screens

| Call | Screen | What it does |
|---|---|---|
| `GET /v1/settings`, `PUT /v1/settings` | Home: What to clean, How often. Settings: Cleaning | `{kinds:[...], min_conf, test_mode, schedule:{freq, time, first_at, repeat_days}, updated_at}`. `freq` is `off`, `daily`, `every_3_days`, `weekly` or `custom` (custom needs `first_at`). PUT may send only the fields that changed. Also updates `/v1/rules` |
| `POST /v1/inventory` `{sync_id, hashes:[...], done}` | after each scan | Which photos are on the phone, in parts of up to 5000 hashes with the same `sync_id`. The part with `done:true` replaces the old list (`{stored, removed, total}`) |
| `GET /v1/summary` | Home: hero and counts | `{gallery, labeled, not_labeled, with_text, ready_to_clean, ready_by_kind, by_kind:{kind:{photos, with_text, would_clean}}, kept, settings}`. Same rules as the phone: ID cards, documents and personal photos (score >= 0.5) and restored photos are never ready to clean |
| `GET /v1/photos?kind=&q=&ready=1&limit=&offset=&format=csv` | Photo list, CSV | This phone's labeled photos `{hash, kind, conf, protected, caption, text}`. `q` searches the caption and the text in the photo. `format=csv` downloads all matches |
| `POST /v1/events` `{events:[...]}` | Trash, clean runs | History: `{type, at, count, bytes, failed, kinds:{kind:n}, test_mode, hashes?}`, type `trash`, `delete_forever`, `restore`, `trash_deleted`, `clean_run`, `scan` or `cloud`. Hashes sent with `restore` are kept out of "ready to clean" |
| `GET /v1/history?days=7` | Trash | `{totals:{trashed, restored, deleted_forever, bytes_freed, clean_runs}, events:[...]}` |
| `GET /v1/rules`, `PUT /v1/rules` | (older app versions) | `[{category, action:"trash", min_conf, schedule?}]`, stored per device |

### Documents

The phone reads the words in each document itself (PDF, Word, Excel, PowerPoint, OpenDocument, RTF, HTML, EPUB, text) with Android's built-in tools, masks long numbers (Aadhaar, account, card, phone: only the last 4 digits stay; PAN keeps its pattern), and sends at most 6000 characters. A scanned PDF with no words comes as a JPEG of page 1 instead. The server stores only the answer, never the text.

| Call | What it does |
|---|---|
| `POST /v1/documents/lookup` `{hashes:[...]}` | `{known:{hash:{kind, confidence, title, summary, language, important, sensitive, junk, source, model}}, unknown:[...]}`, up to 5000 hashes |
| `POST /v1/documents/classify` `{docs:[{hash, name, ext, size, pages, folder, text, truncated, locked, image?}]}` | Up to 10 documents; `text` up to 8000 characters, or `image` (base64 JPEG under 400 KB) for a scan. Same reply budget as `/v1/classify`: unfinished ones come back as `{pending:true}` errors, pick them up with lookup. `source` says what the AI read: `text`, `image` or `name` |

Document kinds: `id_proof, bank_finance, bill_receipt, tax, insurance, medical, certificate, study, work, legal_property, travel, government, personal, book, forward_junk, other_doc`. `junk` (0 to 1) is how safe it is to delete; a document marked `important` never gets more than 0.2. Bump `DOC_V` in `src/documents.js` to re-sort every document.

When the AI runs: only when the user taps Scan documents (AI) or Sort with AI, and only for documents whose hash is in neither the phone's cache nor `/v1/documents/lookup`. Each document goes to the AI once, whichever phone has it; an edited file has a new hash and is read again. The scheduled clean never sends documents. Step-by-step table: `../frontend/README.md`, "Documents: when the AI is used".

Settings, the photo list and history are per device. Labels stay shared: a photo labeled once is never sent to the AI again, whichever phone has it.

Labels are a confidence from 0 to 1 for every category, so a new rule never needs a re-run: `wishes_greeting, god_religious, festival, document, id_card, screenshot, person_photo, food, nature, meme_forward, other`.

### Move to cloud

People move files to the cloud and the app then deletes them from the phone, camera files too. When a file is brought back to the phone, the app deletes it here. Every account has its own storage and never reaches the files of another. The app also opens files straight from here, with `Range` for playing videos. The files go to Amazon S3, storage class S3 Standard, as `swift/<account>/<file id>.bin`. Set-up is in `DEPLOY.md`, section 5; `npm run check-cloud` tries the settings. Off until `S3_BUCKET` and `CLOUD_KEY` are set and the bucket works: `GET /health` says `cloud: {on}`, or `{on: false, problem}` with what is wrong, and the app hides its buttons until then. The server looks again every minute, so no restart is needed once AWS is put right. Without `S3_BUCKET`, files stay in `CLOUD_DIR` on the server instead.

**Encryption.** Each part is encrypted as it arrives (AES-256-CTR, a key of its own for every file, made from `CLOUD_KEY` with HKDF), so neither S3 nor the server's disk ever holds a readable file. Small pictures, names and folders are encrypted with AES-256-GCM. Email addresses, sizes, dates, kinds and SHA-256 values are in the database as they are. S3 encrypts everything once more (SSE-S3). The server has the key, so it is not end-to-end encryption: who runs the server can open files. **Without `CLOUD_KEY` the files are lost**, so keep a copy of it, and back up the database: it says which file is whose.

**The way to "done".** The phone sends parts, the server puts them together, decrypts the result and compares its SHA-256 with the one from the phone. Then the file goes to S3 with the SHA-256 of the encrypted bytes, S3 refuses it if it does not match, and the server asks S3 for that value again before it answers. If anything is in doubt the answer is an error and the phone keeps its file.

Anyone who can reach the server can make an account, so `CLOUD_GB_PER_USER` and `CLOUD_GB_TOTAL` limit what they can use, and with it the AWS bill.

All calls need the phone's token; the ones for files also a phone that is signed in.

| Call | What it does |
|---|---|
| `GET /v1/cloud` | `{on, signed_in, email, files, used_bytes, quota_bytes, max_file_bytes, chunk_bytes}` |
| `POST /v1/cloud/account` `{email, password}` | Makes an account and signs this phone in. Returns a `recovery_code`, shown once |
| `POST /v1/cloud/login`, `/logout`, `/reset` `{email, recovery_code, password}` | Sign in and out; a new password with the recovery code (signs other phones out). 10 tries in 15 minutes |
| `POST /v1/cloud/account/code`, `/account/delete` `{password}` | A new recovery code; deletes the account with all its files |
| `POST /v1/cloud/files` `{sha256, size, name, path, kind, taken_at}` | Starts an upload or goes on with one: `{id, offset, done}` |
| `PUT /v1/cloud/files/<id>?offset=<n>` | The next part, up to `chunk_bytes`. Returns the new `offset`; 409 with the right `offset` if it does not fit |
| `POST /v1/cloud/files/<id>/finish` | Checks the file, stores it in S3 and has S3 confirm it. `{done:true, sha256, size}` only if every byte is right; 422 if not (send it again), 503 if S3 does not answer. **The phone deletes its file only after this** |
| `GET /v1/cloud/files?limit=&before=` | The files, newest first, with `next` for the next page |
| `GET /v1/cloud/files/<id>`, `/thumb` | The file (`Range` works), its small picture |
| `PUT /v1/cloud/files/<id>/thumb`, `DELETE /v1/cloud/files/<id>` | Stores the small picture (JPEG under 200 KB); deletes the file |

## How it is built

- `src/server.js`: HTTP routes, auth, upload limits.
- `src/classifier.js`: concurrency limit, one model call per hash, saves each label as soon as it arrives, logs tokens and cost.
- `src/providers/openai.js`: Responses API, image input, Structured Outputs (strict JSON schema). The OpenAI SDK retries rate limits and server errors with backoff. A bad key or unknown model stops the batch at once (`fatal`).
- `src/providers/mock.js`: offline stand-in. Add another LLM by writing a module with the same `classify()` shape and adding it to `src/providers/index.js`.
- `src/taxonomy.js`: categories, prompt and JSON schema. Bump `TAXONOMY_V` to re-classify everything.
- `src/documents.js`: document kinds, prompt, JSON schema and the checks on what the phone sends.
- `src/library.js`: the app screens' rules on the server: which kind a photo is, what is ready to clean, summary counts, settings and history checks. Keep it in step with `Rules.kt` / `Engine.kt` in the app.
- `src/cloud.js`: Move to cloud: accounts, uploads in parts, the check before "done", limits, clearing uploads left alone for 7 days. `src/crypt.js`: the encryption. `src/storage.js`: Amazon S3 or a folder. `scripts/fake-s3.js`: a stand-in for S3 in the tests. `src/http.js`: helpers shared by the routes.
- `src/store/`: storage. `mongo.js` (MongoDB driver) when `MONGO_DB_URL` is set, else `sqlite.js` (Node's built-in `node:sqlite`). Both have the same methods. `mongo.js` retries the `mongodb+srv` DNS lookup on public DNS when Windows' Node resolver refuses it.

## Cost

`gpt-6-luna` lists at $0.10 per 1M input tokens and $0.50 per 1M output tokens. Check `/v1/stats` (or "AI spend so far" in the app) after the first few hundred images and multiply out before running the whole gallery. Real figure so far: 7,847 photos cost $1.76 (about $0.0002 each). A document sends more text (up to 6000 characters), so expect about $0.0004 per new document. Prices for the cost log are in `.env`.
