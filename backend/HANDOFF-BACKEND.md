# Sift: backend brief (DRAFT v0.1)

> Status (2026-12-15): built in `backend/` (Node.js, OpenAI `gpt-6-luna`, SQLite). Endpoints as below plus `GET /health` and `GET /v1/stats`; register is open (no pair code). The accuracy gate is still open: run the 200-image check before turning off dry run.

## Goal
Private Android APK for one user. It scans the phone gallery (about 5,000 images, camera included), gets each image classified by a vision API (wishes / greetings, gods, etc.), and at a user-set schedule moves the matching files to a trash folder (7 days). The phone does all deleting. The backend only classifies, caches and stores labels and rules.

## Flow
1. APK lists images via MediaStore, computes SHA-256 of each file, makes a 512px JPEG thumbnail.
2. APK asks `lookup` which hashes are already known; uploads thumbnails only for unknown hashes, in batches, on Wi-Fi only, resumable.
3. Backend calls the vision model, stores `hash -> labels`, returns them.
4. APK downloads labels and rules; at schedule time it applies rules locally and moves matching files to trash.
5. A new image later = a new hash = one classification. Old labels are never recomputed (labels are per image, not clustering).

## Endpoints (draft, please push back)
- `POST /v1/devices/register` -> `{device_id, token}`; every later call uses `Authorization: Bearer <token>`.
- `POST /v1/lookup` body `{hashes:[...]}` -> `{known:{hash:{labels,model,taxonomy_v}}, unknown:[hash...]}`
- `POST /v1/classify` multipart: `items` JSON `[{hash, bucket, rel_path, size, width, height}]` + one thumbnail file per item -> `{results:[{hash, labels:{tag:confidence}, top, caption, model, taxonomy_v}]}`. Max 50 per call. Idempotent by hash.
- `GET /v1/rules`, `PUT /v1/rules` -> `[{category, action:"trash", min_conf, schedule:{time:"02:00", every_days:3}}]`
- `GET /v1/labels?since=<ts>` -> labels changed since a timestamp (so the phone syncs incrementally).

## Taxonomy v1 (one call returns all tags, so a new rule needs no re-run)
wishes_greeting, god_religious, festival, document, id_card, screenshot, person_photo, food, nature, meme_forward, other. Plus a one-line caption. The folder name (`bucket`, `rel_path`) is sent as a hint to the model.

## Stored
`hash, labels(json), top, model, taxonomy_v, first_seen, device_id`. Thumbnails are used in memory and discarded; no images are stored. Cache key = hash + taxonomy_v (re-classify only if the taxonomy changes).

## Numbers we expect (to be confirmed by the phone speed test)
- About 5,000 images, thumbnail about 50 KB, so about 250 MB of uploads in total (less after duplicates).
- Backlog is a one-time job; afterwards only new images.

## Engineering requirements
- Vision provider behind one interface (the model name is config: OpenAI is the plan; keep it swappable).
- Queue + retry with backoff, rate-limit handling, per-request timeout, resume after a crash.
- Cost logging per call (tokens or price per image) so we can see total spend.
- Secrets only in env variables, never in the repo or the APK. The APK never holds the vision API key.
- Mock server first, so Android work is not blocked.

## Accuracy gate (before trusting any delete)
200 hand-labeled images; compare 2-3 candidate models; for categories that get deleted, require precision >= 95% (suggested). Low-confidence items are never auto-moved.

## Out of scope
WhatsApp sender-based cleaning, video and audio, Play Store.

## Open questions
Hosting (small VPS vs Cloud Run), DB (SQLite vs Postgres), which model name and price, what the user-facing "rules" screen sends.
