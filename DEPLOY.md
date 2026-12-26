# Put the backend on the internet (Render)

After this the phone connects to `https://<name>.onrender.com` from any network (mobile data or any Wi-Fi). The PC does not need to be on. Data stays in your MongoDB Atlas database `sift_db`.

## 1. Code on GitHub (private repo)
Render deploys from a GitHub repository. The root `.gitignore` keeps `backend/.env`, `node_modules` and build output out of it, so secrets are not uploaded.

## 2. MongoDB Atlas: allow Render
Render's free plan has no fixed IP address. In Atlas, **Network Access > Add IP Address > Allow access from anywhere (0.0.0.0/0)**. The database user and password still protect the data; use a strong password.

## 3. Create the service on Render
1. Sign up at https://render.com with your GitHub account.
2. **New > Blueprint**, pick the repository. Render reads `render.yaml` and creates `sift-backend`.
3. It asks for two secrets. Enter them there (not in any file in the repo):
   - `OPENAI_API_KEY`: your OpenAI key (make a new one; the old one was shown in chat).
   - `MONGO_DB_URL`: the same `mongodb+srv://...` value as in `backend/.env`.
4. Deploy. When the log shows `store=mongo db=sift_db`, open `https://<name>.onrender.com/health`; it should show `"ok":true`.

## 4. Phone
In the app, **AI backend**: Server URL `https://<name>.onrender.com`, **Connect**.

## 5. Move to cloud (optional)
Off until the server has a folder for the files. **Not on Render's free plan:** its disk is emptied on every restart, and the phone has already deleted its copy by then.

1. Deploy this version of `backend/` (`npm ci --omit=dev`, then restart).
2. Make a folder on a disk that stays, readable only by the user the server runs as, for example:
   `sudo install -d -m 700 -o <server user> /var/lib/sift-cloud`
   On a paid Render service, add a disk and use a folder in it.
3. Set `CLOUD_DIR=/var/lib/sift-cloud` in the server's environment, and `CLOUD_GB_PER_USER`, `CLOUD_GB_TOTAL` to what the disk can hold. Restart.
4. `https://<server>/health` must show `"cloud":{"on":true`. The app shows its Cloud buttons the next time it is opened.
5. Back up that folder and the database every day, and try once to bring a file back from the backup.

nginx works as it is (parts are under 1 MB). With `client_max_body_size 10m;` and `CLOUD_CHUNK_BYTES=8000000` uploads are faster. For Google Play, the Data safety form must then also list email address, photos, videos, audio, files, and the link for deleting an account.

## Notes
- There is no pair code: anyone who knows the URL can register and use the server, and so your OpenAI key. Keep the URL private and set a monthly spending limit in the OpenAI dashboard.
- Free plan: the service sleeps after 15 minutes without requests, and the first request afterwards takes about a minute. The app waits up to 60 seconds; if Connect fails once, tap it again. A paid plan ($7/month) keeps it awake.
- Code changes: push to GitHub and Render redeploys by itself.
- Spend: the "AI spend so far" button in the app, or `GET /v1/stats`.
