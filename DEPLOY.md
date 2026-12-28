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

## 5. Move to cloud with Amazon S3 (optional)
Off until these steps are done. Files are encrypted on the server and then stored in your own S3 bucket (S3 Standard). The phone never gets the AWS keys.

**A. The bucket** (https://console.aws.amazon.com/s3)
1. **Create bucket**, region **Asia Pacific (Mumbai) ap-south-1**, a name nobody else has, for example `swift-files-<your company>`.
2. Leave the rest as it is: **Block all public access** stays on, encryption stays SSE-S3. Use this bucket for nothing else, and add no lifecycle rule that deletes files.

**B. A user that may use only this bucket** (https://console.aws.amazon.com/iam)
1. **Policies > Create policy > JSON**, paste this with your bucket name in both places, and name it `swift-files`:
   ```json
   {
     "Version": "2012-10-17",
     "Statement": [
       { "Effect": "Allow", "Action": ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"], "Resource": "arn:aws:s3:::YOUR-BUCKET/swift/*" },
       { "Effect": "Allow", "Action": "s3:ListBucket", "Resource": "arn:aws:s3:::YOUR-BUCKET" }
     ]
   }
   ```
2. **Users > Create user**, name `swift-server`, no console access, **Attach policies directly**, tick `swift-files`.
3. Open the user, **Security credentials > Create access key > Application running outside AWS**. Copy both values now; AWS shows the secret only once. Never make keys for the root account.

If the server itself runs on AWS (EC2), give it a role with the same policy instead and leave both keys empty.

**C. The settings of the server** (`backend/.env`, or the dashboard of the host)
```
S3_BUCKET=swift-files-yourcompany
AWS_REGION=ap-south-1
AWS_ACCESS_KEY_ID=AKIA...
AWS_SECRET_ACCESS_KEY=...
CLOUD_KEY=...
```
`npm run cloud-key` makes a `CLOUD_KEY`. **Keep a copy of it somewhere safe that is not the server** (a password manager). Files stored with it cannot be opened without it, by anyone, and it must never change.

**D. Try it and start**
1. Put this version of `backend/` on the server and run `npm ci --omit=dev`.
2. `npm run check-cloud` stores, reads and deletes a small test file. It must end with `READY`; otherwise it says which setting is wrong.
3. Restart the server. `https://<server>/health` must show `"cloud":{"on":true,"storage":"s3"`. If it shows `"problem"`, that is what to put right.
4. Open the app twice. The cloud buttons appear once it has asked the server. Move one unimportant file, bring it back and open it, before you move anything that matters.

**What it costs:** AWS bills the stored gigabytes, a little for each request, and data sent out of AWS when files are brought back (https://aws.amazon.com/s3/pricing). `CLOUD_GB_TOTAL` (50) limits what all accounts together can store and `CLOUD_GB_PER_USER` (5) one account. Set a budget alert too: **Billing > Budgets**.

**Back up the database every day.** S3 keeps the files, but only the database says whose they are and what they are called.

nginx works as it is (parts are under 1 MB). With `client_max_body_size 10m;` and `CLOUD_CHUNK_BYTES=8000000` uploads are faster. For Google Play, the Data safety form must then also list email address, photos, videos, audio, files, and the link for deleting an account.

Without S3: set `CLOUD_KEY` and `CLOUD_DIR` (a folder on a disk that stays, readable only by the server's user) and leave `S3_BUCKET` empty. Then back up that folder too. Do not change from one to the other while files are stored; the server notices and keeps the cloud off.

## Notes
- There is no pair code: anyone who knows the URL can register and use the server, and so your OpenAI key. Keep the URL private and set a monthly spending limit in the OpenAI dashboard.
- Free plan: the service sleeps after 15 minutes without requests, and the first request afterwards takes about a minute. The app waits up to 60 seconds; if Connect fails once, tap it again. A paid plan ($7/month) keeps it awake.
- Code changes: push to GitHub and Render redeploys by itself.
- Spend: the "AI spend so far" button in the app, or `GET /v1/stats`.
