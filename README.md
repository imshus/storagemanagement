# Sift Clean

Gallery cleanup for one phone: an LLM labels each photo (wishes, gods, memes, documents and so on), and the phone moves the kinds you choose to a 7-day trash.

| Folder | What | Start here |
|---|---|---|
| [`frontend/`](frontend/) | Android app (Kotlin). Open this folder in Android Studio. | [`frontend/README.md`](frontend/README.md) |
| [`backend/`](backend/) | Server (Node.js + OpenAI `gpt-6-luna`). Labels thumbnails, stores labels and rules. | [`backend/README.md`](backend/README.md) |

The original backend brief is [`backend/HANDOFF-BACKEND.md`](backend/HANDOFF-BACKEND.md).

To run the backend on the internet (no shared Wi-Fi needed), see [`DEPLOY.md`](DEPLOY.md).

## Quick start (local)
1. Backend: `cd backend`, `npm install`, copy `.env.example` to `.env`, fill in `OPENAI_API_KEY`, `npm start`.
2. Frontend: open `frontend/` in Android Studio, build and install the APK.
3. In the app: **AI backend** card, the server URL `https://phoneclean.amitaash.com` is prefilled, tap **Connect**, then **Sync + classify now**.
