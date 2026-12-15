# Sift Clean: Android app (frontend)

The phone side of Sift. Native Kotlin, no external dependencies. It talks to the server in `../backend`.

## Build
1. Open **this `frontend` folder** in Android Studio (or use the command line below).
2. Create `local.properties` here with your SDK path: `sdk.dir=C\:/path/to/Android/Sdk`
3. `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`)
4. APK: `app/build/outputs/apk/debug/app-debug.apk`

Requires JDK 17+ and Android SDK 36. Min SDK 26, target SDK 35.

## Install note
This app asks for All files access, so Google Play Protect may block the install. Turn off "Scan apps with Play Protect" on the test device, or install with `adb install`.

## What it does
- Setup screen for the permissions it needs (all files, battery, notifications, gallery, exact alarms).
- Gallery scan (MediaStore, folder-wise counts) and a speed test (thumbnail + SHA-256 per image).
- **AI cleaning** with the backend: the phone hashes every image, the LLM labels each new image once from a 512px thumbnail, and the clean rules move matching images to `/SiftTrash/<date>` (kept 7 days, restorable).
- A schedule: an exact alarm starts a foreground service. With the backend connected it labels new photos, then applies the rules; without it, it moves files from `/SiftTest/in` (test mode). Works with the screen locked; re-armed after a reboot.
- Everything is logged to `clean.log` and can be shared from the Log card.

## Using the AI clean
1. Put the backend on the internet (see `../DEPLOY.md`), or for local testing run it on a PC on the same Wi-Fi (`../backend/README.md`).
2. In the app, **AI backend**: the server URL is already filled in from `frontend/.env` (`BACKEND_URL`, default `https://phoneclean.amitaash.com`); tap **Connect**. To point the app at another backend, change `BACKEND_URL` in `frontend/.env` (copy it from `.env.example` if missing) and rebuild. For a backend on your own PC use `http://10.0.2.2:8787` (emulator) or `adb reverse tcp:8787 tcp:8787` + `http://localhost:8787` (USB phone); other plain-http addresses are blocked.
3. Tap **Sync + classify now** (Wi-Fi only by default). Progress goes to the Log. It can be stopped and re-run; finished images are never sent again.
4. **AI summary** shows what the LLM found. **Clean rules**: tick the kinds to remove and the minimum confidence (70% or more).
5. **Dry run is on by default**: **Run clean now** only logs what would move, with the AI's caption for each. Check that list, then untick Dry run and save.
6. **Restore last clean** moves the last day's files back; restored images are never moved again.

Safety rails on the phone: if the AI gives an image 50% or more for ID card, document or personal photo, it is never moved, whatever the rules say. Images with no AI label are never moved.

## Code map (`app/src/main/kotlin/com/sift/clean`)
- `MainActivity.kt`: the whole UI.
- `Scheduler.kt`, `AlarmReceiver.kt`, `BootReceiver.kt`: alarm scheduling.
- `CleanService.kt`: foreground service that runs the job (sync, then clean).
- `Backend.kt`: HTTP client for the backend (pairing, lookup, thumbnail upload, rules).
- `Sync.kt`: hash, lookup, classify loop (Wi-Fi only, resumable).
- `LabelStore.kt`: on-phone SQLite cache of hashes, labels and restored images.
- `Rules.kt`: clean rules and the safety limits.
- `Engine.kt`: AI clean, restore, trash purge (7 days), and the old test mode.
- `Gallery.kt`: MediaStore listing, thumbnails, SHA-256 and the speed test.
- `CleanLog.kt`: simple file log.
