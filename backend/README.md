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

Edit `.env`: set `OPENAI_API_KEY` and a long `PAIR_CODE`. Then:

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

Listens on `http://localhost:8787` only; no other device on the network can reach it. If `PAIR_CODE` is not in `.env`, a new one is made for each run and printed in the console. `npm run dev` is the same, and also restarts on code changes. `npm start` is the network/production mode (Render uses it) and needs `PAIR_CODE`.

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
| `POST /v1/devices/register` `{pair_code, name}` | Returns `{device_id, token}`. Ten wrong codes lock pairing for 10 minutes |
| `POST /v1/lookup` `{hashes:[...]}` | `{known:{hash:{labels,top,caption,model,taxonomy_v}}, unknown:[...]}`, up to 5000 hashes |
| `POST /v1/classify` multipart | Field `items` = JSON `[{hash,bucket,rel_path,size,width,height}]`, plus one JPEG/PNG/WEBP per item in a field named by its hash. Max 50. Returns `{results:[...], errors:[{hash,error,retryable,fatal}]}`. Never calls the LLM twice for the same hash |
| `GET /v1/rules`, `PUT /v1/rules` | `[{category, action:"trash", min_conf, schedule?}]`, stored per device |
| `GET /v1/labels?since=<ms>` | Labels changed after a timestamp, 2000 per page (`next_since`, `more`) |
| `GET /v1/stats` | Calls, tokens and dollars spent, per model |

Labels are a confidence from 0 to 1 for every category, so a new rule never needs a re-run: `wishes_greeting, god_religious, festival, document, id_card, screenshot, person_photo, food, nature, meme_forward, other`.

## How it is built

- `src/server.js`: HTTP routes, auth, upload limits.
- `src/classifier.js`: concurrency limit, one model call per hash, saves each label as soon as it arrives, logs tokens and cost.
- `src/providers/openai.js`: Responses API, image input, Structured Outputs (strict JSON schema). The OpenAI SDK retries rate limits and server errors with backoff. A bad key or unknown model stops the batch at once (`fatal`).
- `src/providers/mock.js`: offline stand-in. Add another LLM by writing a module with the same `classify()` shape and adding it to `src/providers/index.js`.
- `src/taxonomy.js`: categories, prompt and JSON schema. Bump `TAXONOMY_V` to re-classify everything.
- `src/store/`: storage. `mongo.js` (MongoDB driver) when `MONGO_DB_URL` is set, else `sqlite.js` (Node's built-in `node:sqlite`). Both have the same methods. `mongo.js` retries the `mongodb+srv` DNS lookup on public DNS when Windows' Node resolver refuses it.

## Cost

`gpt-6-luna` lists at $0.10 per 1M input tokens and $0.50 per 1M output tokens. Check `/v1/stats` (or "AI spend so far" in the app) after the first few hundred images and multiply out before running the whole gallery. Prices for the cost log are in `.env`.
