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

## Notes
- There is no pair code: anyone who knows the URL can register and use the server, and so your OpenAI key. Keep the URL private and set a monthly spending limit in the OpenAI dashboard.
- Free plan: the service sleeps after 15 minutes without requests, and the first request afterwards takes about a minute. The app waits up to 60 seconds; if Connect fails once, tap it again. A paid plan ($7/month) keeps it awake.
- Code changes: push to GitHub and Render redeploys by itself.
- Spend: the "AI spend so far" button in the app, or `GET /v1/stats`.
