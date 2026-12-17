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
- **Documents**: Scan documents (AI) on Home reads each document's words on the phone and the AI sorts it into a kind (bank, bills, ID, tax, medical, certificates, study, forwards...) with a title and summary; a list per kind, most files on top. Needs All files access.
- Everything is logged to `clean.log` and can be shared from the Log card.

## Using the AI clean
1. Put the backend on the internet (see `../DEPLOY.md`), or for local testing run it on your PC (`../backend/README.md`).
2. The app connects by itself to `BACKEND_URL` from `frontend/.env` (default `https://phoneclean.amitaash.com`); there is no server screen. To use another backend, change `BACKEND_URL` (copy `.env.example` if missing) and rebuild. For a backend on your own PC use `http://10.0.2.2:8787` (emulator) or `adb reverse tcp:8787 tcp:8787` + `http://localhost:8787` (USB phone); other plain-http addresses are blocked.
3. Tap **Scan new photos** (Wi-Fi or mobile data). Progress goes to the Log. It can be stopped and re-run; photos already labeled (on the phone or in MongoDB) are never sent again.
4. **AI list** shows how many photos of each kind the AI found, and how many have text in them (OCR). **Open photo list** shows every labeled photo with thumbnail, kind, confidence, caption and the text read from it; search it, tick photos, then **Move to trash** or **Delete forever**. **Save list as CSV file** writes it all to `Download/SiftClean/`.
5. **Review & delete** suggests kinds to remove at the confidence set in Clean rules; tick kinds, or tap **List** to pick single photos. Deleting asks first: trash (restorable 7 days) or forever.
6. **Clean rules** + **Schedule** do the same automatically. **Dry run is on by default**: **Run clean now** only logs what would move. **Restore last clean** moves the last day's files back; restored images are never moved again.

Safety rails on the phone: if the AI gives an image 50% or more for ID card, document or personal photo, it is never moved, whatever the rules say. Images with no AI label are never moved.

## Code map (`app/src/main/kotlin/com/sift/clean`)
- `MainActivity.kt`: the whole UI.
- `Scheduler.kt`, `AlarmReceiver.kt`, `BootReceiver.kt`: alarm scheduling.
- `CleanService.kt`: foreground service that runs the job (sync, then clean).
- `Backend.kt`: HTTP client for the backend (pairing, lookup, thumbnail upload, rules).
- `Sync.kt`: hash, lookup, classify loop (any network, resumable).
- `PhotosActivity.kt`: the photo list (thumbnails, OCR text, search, select, trash or delete forever).
- `Audio.kt`: audio scan on the phone, no AI: finds audio files (MediaStore plus the usual call-recording folders), sorts them into Call recordings, Voice recordings, WhatsApp voice notes, WhatsApp audio, Music, Ringtones and Other, and reads call details (number, name, call time) from call-recording file names.
- `AudioActivity.kt`: the audio list: details, play, search, trash or delete forever.
- `Docs.kt`: documents: finds PDF, Word, Excel, PowerPoint and text files, reads their words on the phone (zip and XML readers for Office files, PdfRenderer for page count and the page-1 picture of scans), masks long numbers, and has the backend's AI sort them (bank, bills, ID, tax, medical, study, forwards...). Labels are cached on the phone (`LabelStore`).
- `PdfText.kt`: reads the words out of a PDF with only Java's zip inflater (Tj/TJ text and the fonts' ToUnicode maps, so Hindi works). Android 15+ uses the system's own PDF text reader first.
- `DocumentsActivity.kt`: the document list: Sort with AI (and Stop), search title, summary or file name, kind dropdown, details (what the AI says), open, trash or delete forever, with a warning for important or private papers.
- `Ui.kt`: design colours, the switch, chips layout and trash tiles (design: `../sift-clean/preview/index.html`).
- `ServerSync.kt`: sends settings (What to clean, How often, confidence, test mode), the photo list after a scan, and the clean history to the backend; restores settings after a reinstall. History waits on the phone when offline.
- `LabelStore.kt`: on-phone SQLite cache of hashes, labels and restored images.
- `Rules.kt`: clean rules and the safety limits.
- `Engine.kt`: AI clean, restore, trash purge (7 days), and the old test mode.
- `Gallery.kt`: MediaStore listing, thumbnails, SHA-256 and the speed test.
- `CleanLog.kt`: simple file log.
