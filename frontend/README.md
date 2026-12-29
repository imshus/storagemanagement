# Swift: Android app (frontend)

The phone side of Swift (called Sift Clean before 3.0; the package name, `SiftTrash` and `Download/SiftClean` keep the old name so nothing is lost). Native Kotlin. Its only library is Google's own sign-in window (`play-services-auth`). It talks to the server in `../backend`.

## Build
1. Open **this `frontend` folder** in Android Studio (or use the command line below).
2. Create `local.properties` here with your SDK path: `sdk.dir=C\:/path/to/Android/Sdk`
3. Two APKs from the same code (flavors in `app/build.gradle.kts`):
   - `gradlew.bat assembleUsbDebug`: **usb**, with the WhatsApp notification reader. `app/build/outputs/apk/usb/debug/app-usb-debug.apk`
   - `gradlew.bat assembleShareDebug`: **share**, without it. `app/build/outputs/apk/share/debug/app-share-debug.apk`
4. Google Play bundle: `gradlew.bat bundleUsbRelease` gives `app/build/outputs/bundle/usbRelease/app-usb-release.aab`, signed with the upload key from `keystore.properties` (git-ignored, next to `sift-upload.jks`; keep a backup of both). Without that file, release builds use the debug key, which Play does not accept.

Requires JDK 17+ and Android SDK 36. Min SDK 26, target SDK 36.

## Install note
Google Play Protect blocks installing an APK that has a notification listener when it is opened from WhatsApp, Files or a browser ("App blocked to protect your device"; India fraud protection). So:
- **usb** APK: install over USB with `adb install -r`. Turn on Notification access in Settings, or from the PC: `adb shell cmd notification allow_listener com.sift.clean/com.sift.clean.WaListener`.
- **share** APK: installs from WhatsApp or Files. WhatsApp names come from chat import.
- **Google Play** (Internal testing or later): installs from Play are not blocked, notification reader included. Privacy policy: [PRIVACY.md](../PRIVACY.md).

The two APKs share one app ID: installing one replaces the other. Debug and release builds are signed with different keys, so Android will not install one over the other without uninstalling first (which deletes the app's data).

## What it does
- **Look** (design: `../sift-clean/design/swift-3.6.html`): gold on warm white, or on near-black in the dark theme. Every page has its name and size at the top; the buttons for ticked files float over the end of the list and are there only while something is ticked. The cloud and Delete always stand side by side there, also when everything is ticked.
- **Home**: three wheels to swipe between, Phone storage, WhatsApp storage and Google storage, with the real sizes. The buttons above the wheel switch too. Tap a part or its name to see it split into categories, the biggest first: photos by kind (AI), videos by folder, documents by kind or file type, WhatsApp files by chat (inside a chat all files are one grid, by type, and in a group by sender). Photos open as a grid of all of them, newest day first, with **All / Kind / Folder** above it. Tap a category for its files (largest first, or newest first). Parts and categories with nothing in them are hidden; a link shows them. Apps shows the size of each app category (games, chat, money, ...) once Usage access is allowed, plus WhatsApp's files, installer files and what the system takes. Files on an SD card have their own row: they are not part of the phone's storage, and the trash on the phone cannot take them.
- **Preview**: tap any file (photos, videos, documents, calls, WhatsApp, Trash) to see it on the whole screen. Swipe for the next one, pinch or double tap to zoom. A video starts at once (videos have a play mark in the lists), a PDF shows all its pages to scroll through, sharp at any zoom, also with a password on Android 15 or a phone with a recent Google Play system update; Excel, CSV and OpenDocument tables show as a table with its sheets, letters and row numbers (tap a cell to read all of it); Word, PowerPoint and text files show their words. All of it is read on the phone. Open shows any file in its own app, WhatsApp documents too. Below: Delete (to the trash, with Undo), Details, Open; for a file in the Trash: Restore, Details, Delete forever.
- **Delete one, some or all**: the trash can on every picture of a grid; swipe a row to the left in any file list, or push a picture, video or recording up in the preview; Delete in the preview; the trash can on every category (kinds, folders, chats, and the kinds on Home) for everything in it; or tick files (the check box on every picture and row, or on a whole day) and delete them at the bottom, where the button is only while something is ticked. Home, More, **Delete files** takes whole parts at once: all photos, all documents, or everything. One tap deletes, without a question: everything goes to the trash for 7 days, with **Undo** right after. Deleting a whole category or part keeps the files that look important (ID cards, papers, photos of people) and camera files; those are deleted one by one or ticked (Select all takes them where a page shows only camera files).
- **Move to cloud**: a cloud button on every photo, video, audio and file, "To cloud" in the preview, and next to Delete everywhere: at the bottom of each page (ticked files), on every category (all of it except camera files; green when nothing of it is left on the phone, then a tap brings it back), in Delete files and in Review next cleanup. Needs the cloud switched on at the server (`DEPLOY.md`, section 5; files are kept encrypted in Amazon S3) and an account (Home or Settings, Cloud). Until then the buttons are hidden. Each file is sent in parts, the server checks and stores it, and only when its SHA-256 is confirmed does the phone delete its own. One tap starts it, without a question, both ways. It goes on in the background with a notification (Pause is there). With mobile data up to 500 MB start at once; more than that waits for Wi-Fi, or for **Go on** on the Cloud page, and goes on where it stopped. That goes for camera files and the SD card too: only the cloud ever takes those off the phone, never Delete or the automatic clean. The file stays in the same place in every list with a **green cloud**, and opens from there. A tap on the green cloud brings it back into its old folder and, once its SHA-256 is checked, deletes the copy in the cloud.
- **Cloud page**: every login has its own storage (5 GB, see `CLOUD_GB_PER_USER`), shown by kind: photos, videos, audio, files. A tap opens a file straight from the cloud, with swiping to the next one: videos and audio play while they load, photos and documents are fetched into the app's own folder (at most 200 MB, the oldest go first, gone after signing out). Bring back puts a file into its old folder, checked by its SHA-256. When another login signs in, whatever was still waiting for the first one is dropped and stays on the phone.
- **Delete without the Trash** (Settings, off at first): what you delete is gone at once, after a question that also offers the Trash. The automatic clean always uses the Trash.
- **Auto delete everywhere**: each part (Photos, Videos, Calls, Documents, installer files, and every WhatsApp part) and each category in it (a folder, a kind, one chat) has an **Auto delete** row: off, or files older than 1, 7, 30 or 90 days, with how many would go now. They run with the schedule, and show on Home under Auto cleanup.
- **Search in auto delete**: the search field under Auto delete on Home opens a list of everything auto delete can be switched on for: whole parts, every kind of photo, audio and document, and every WhatsApp group and person, each with its switch. A phone number is found with or without spaces and country code.
- **Auto cleanup**: a switch per kind of photo, and **+ Auto** for rules such as "Videos older than 30 days". The sheet shows how many files would go before you add the rule. Photos the AI has not read yet have their own row, with Scan. Always kept: camera files, files from the last 24 hours, files you sent, restored files, photos of people, ID cards, important papers, and photos or documents the AI has not read.
- **Review next cleanup**: everything the next scheduled clean would move, as pictures. Move it now, or untick files: those are never cleaned again.
- **Apps** (Apps under the phone wheel, or More): every app on the phone with its size and cache, search, and Largest, Most cache or Name. The trash can uninstalls one app, ticks and the button below several, one after another; Android asks for each of them. **Clear all** clears the caches Android can clear for all apps at once (Android 11 and newer, after its own question); the rest of the cache lies inside each app, and only the phone's page of that app can clear it: the broom opens it. Apps that came with the phone have no Uninstall.
- **Google** (third wheel): connect a Google account to see what Drive, Gmail and Photos take. Lists the large files in Drive, mails with files over 5 MB, and promotions older than 6 months (never marked or important ones). Delete one or many, to Google's own Trash (30 days) with Undo; **Empty** clears the Trash of Drive for good, after a question. The phone talks to Google directly; nothing goes to the backend. Google lets no other app clean Google Photos, so that row only opens it. Needs the set-up below.
- **Activity** (the bell): each scheduled clean with scanned, moved and size, and every move, restore, delete and schedule change. On the phone only.
- **Settings**: System, Light or Dark, the permissions (on Android 11 and newer, All files access also covers photos and audio), minimum AI confidence, test mode, privacy policy, logs.
- Gallery scan (MediaStore, folder-wise counts) and a speed test (thumbnail + SHA-256 per image).
- **AI cleaning** with the backend: the phone hashes every image, the LLM labels each new image once from a 512px thumbnail, and the clean rules move matching images to `/SiftTrash/<date>` (kept 7 days, restorable).
- A schedule (daily, every 3 days, weekly at a time you choose, or custom): an exact alarm starts a foreground service, which labels new photos (and new documents, if you agreed to that), then applies the rules. Works with the screen locked. The time of day does not drift. The alarm is set again after a restart, an app update and each time the app opens; a run that was missed (phone off, app stopped by a battery saver) is made up for then. A background job 20 minutes later steps in when the alarm never comes, and the same work runs as a job when Android does not allow the service. Home shows the last run, and asks for "Run in the background" and "Exact alarms" when they are missing.
- **Documents**: Sort documents with AI (Home, More) reads each document's words on the phone and the AI sorts it into a kind (bank, bills, ID, tax, medical, certificates, study, forwards...) with a title and summary; a list per kind, most files on top. Needs All files access.
- **Call recordings by name**: Calls, then All audio, name folders and more, shows one folder per contact (or number), the one with the most recordings on top. A folder shows that person's numbers, how many recordings, total length, incoming and outgoing, first and last call, and **Save details (CSV)** to `Download/SiftClean/`. Files stay where they are.
- **Sort**: everything is sorted by the storage it takes, not by the number of files. The audio, document and WhatsApp lists also have a Sort dropdown (newest, oldest, biggest, smallest, longest, shortest, name).
- **WhatsApp: who sent it**: WhatsApp's files hold no sender (names like `IMG-20261220-WA0012.jpg`, photo details stripped) so names come from three places:
  - **WhatsApp backup (all chats, old files too, automatic)**: the user turns on WhatsApp's End-to-end encrypted backup with a 64-digit key and types the key into Swift once. Swift then opens each new nightly `msgstore.db.crypt15` on the phone, reads file path, chat and sender (never message text), and deletes the opened copy. The key is kept encrypted by the Android Keystore; nothing is uploaded. The backup holds phone numbers, not the names saved on the phone, so the WhatsApp screen asks for Contacts to show names. WhatsApp does not support reading backups officially, so an update can break it.
  - **Chat import (no permission, old files too)**: in WhatsApp, chat, ⋮, More, Export chat, Include media, then Swift (or "Add names from a chat" in the app, to pick a saved export). Each line such as `20/12/26, 10:15 am - Rahul: IMG-20261220-WA0012.jpg (file attached)` gives a file and its sender; group chats show who sent each file. Only file name, chat and sender are kept, on the phone; the chat text is not saved or uploaded. A chat exported without media has no file names.
  - **Notification access (new files)**: Swift reads WhatsApp notifications ("Rahul: 📷 Photo", group "Family", sender "Mom") and links each new file to that chat and sender (same kind within 5 minutes; documents also by name). New files only; open or muted chats show no notification. **Install over USB (adb):** Play Protect blocks installing an APK that has a notification listener from WhatsApp, Files or a browser (India fraud protection). If Android 13 says "Restricted setting": App info, ⋮, Allow restricted settings; or turn it on from a PC with `adb shell cmd notification allow_listener com.sift.clean/com.sift.clean.WaListener`.
  - **Groups** and **People**: two buttons above one list, the search goes through both; tap a name to see its files, with the pictures themselves (tap a picture to see it full screen). Files with no name yet are counted, not listed; they stay on the phone.
- **Calls** (tap Calls under the phone wheel): call recordings by person, with search, "Largest" / "Most recordings" and a bar for each person's share. Tap a person for each recording (date, length, size), tap the play icon to listen, tick and move to the trash.
- **Call recordings into real folders**: in the same audio list, **Move into name folders** moves each person's recordings into `Call Recordings/<Name>/` (name from the file name); **Put back** undoes it. Recordings with no name or number stay. The Phone app's own recording list may stop showing moved files.
- Everything is logged to `clean.log` and can be shared from Settings, Developer tools.

## Google sign-in: set-up at Google (once)
Without it, Connect Google account cannot connect. In the [Google Cloud console](https://console.cloud.google.com/):
1. Make a project, and enable **Google Drive API** and **Gmail API** (APIs & Services, Library).
2. Google Auth Platform: fill in Branding (name, support email, home page and privacy policy: the backend serves both, see `../backend/README.md`, Public pages), Audience **External**, and under Data access add the scopes `.../auth/drive` and `.../auth/gmail.modify`.
3. Clients: make one of type **Android** for each signing key, with the package name `com.sift.clean` and the key's SHA-1: the debug key (`keytool -list -v -keystore %USERPROFILE%\.android\debug.keystore -storepass android`), and for Google Play the **App signing key** from Play Console (App integrity). There is no secret and nothing to put into the app.
4. While the audience is **Testing**, only the test users you list can connect, and Google ends the access after 7 days. **In production** without Google's check, up to 100 people in total can connect, after a warning page. Both scopes are restricted: for everybody Google wants a verification (own domain, home page and privacy policy on it, a demo video, a reason for each scope), and may ask for a yearly security assessment (CASA), which it demands of apps that keep Google data on a server; Swift does not.

## Using the AI clean
1. Put the backend on the internet (see `../DEPLOY.md`), or for local testing run it on your PC (`../backend/README.md`).
2. The app connects by itself to `BACKEND_URL` from `frontend/.env` (default `https://phoneclean.amitaash.com`); there is no server screen. To use another backend, change `BACKEND_URL` (copy `.env.example` if missing) and rebuild. For a backend on your own PC use `http://10.0.2.2:8787` (emulator) or `adb reverse tcp:8787 tcp:8787` + `http://localhost:8787` (USB phone); other plain-http addresses are blocked.
3. Tap **Scan** beside Scan photos with AI (Home, More; Wi-Fi or mobile data). Progress shows in that row. It can be stopped and re-run; photos already labeled (on the phone or in MongoDB) are never sent again. After your first scan, new photos (up to 300) are also read when you open the app, at most every 30 minutes.
4. **All photos** shows every photo on the phone (also those the AI has not read yet) as a grid; search by name, caption or the text in the photo, choose a kind, tick photos, then **Delete** (to the trash) or **Delete forever**. Settings, Developer tools, **Save CSV** writes it all to `Download/SiftClean/`.
5. **Review next cleanup** shows what would go and moves it at once.
6. **Auto cleanup** + **Schedule** do the same automatically. **The automatic clean is on by default** (`Rules.setUpAuto`, once per phone): wishes, religious, memes, festival, food and nature photos go to the trash daily at 2:00 AM. A notice with **Turn off** is shown the first time. Every photo, audio and document kind has its own auto delete switch (audio and documents under Home, More); audio and document kinds start off, skip files less than 1 day old, and never move documents marked Important or not sorted by the AI. Every WhatsApp person, number and group has the same switch (off at first): the clean then moves files received in that chat after 1 day. Files you sent, ID cards and photos of documents, Important documents, restored files, and photos or documents the AI has not read stay. With **Test mode** on (Settings), a clean only logs what would move. **Restore last clean** moves the last day's files back; restored images are never moved again.

Safety rails on the phone: photos in the camera folder (`DCIM/Camera`, `DCIM/100ANDRO` and similar) are the **Camera** kind and are never taken by the automatic clean or together with a whole category; they go only when you delete or tick them yourself, or move them to the cloud. Photos in a Screenshots folder are always **Screenshots**, whatever the AI says. if the AI gives an image 50% or more for ID card, document or personal photo, it is never moved, whatever the rules say. Images with no AI label are never moved.

## Documents: when the AI is used

The AI is used when you tap a button, and before a scheduled clean if you agreed to that. It only gets documents it has never read before.

**1. When it starts.** On **Sort documents with AI** (Home) or **Sort with AI** (Documents list); **Stop** ends it at any time. Also before each scheduled clean, but only if you switched on auto delete for documents (or for a WhatsApp chat with documents) and said OK to the note that new documents are then read by the AI: without that it could not tell the important ones, and they would all stay. Opening the app does not start it.

**2. What happens to each document**

| Step | Where | AI? |
|---|---|---|
| Find PDF, Word, Excel, PowerPoint and text files | Phone | No |
| Make the file's fingerprint (hash: size plus first and last 64 KB) | Phone | No |
| Already sorted before: label from the phone's cache | Phone | No |
| Known to the server (before a reinstall, or from another phone): label from the server | Server | No |
| Still new: the phone reads its words and masks long numbers | Phone | No |
| The words go to the AI, which returns kind, title and summary | Server, AI | **Yes, only here** |
| Scanned PDF with no words: a picture of page 1 goes instead | Server, AI | **Yes** |

**3. Example**
- First scan, 500 documents on the phone: all 500 are new, so all 500 go to the AI once.
- A week later, 20 new PDFs from WhatsApp: only those 20 go to the AI; the other 500 come from the cache, with no AI and no cost.
- App reinstalled: the phone's cache is gone, but the server still has the labels, so the AI is not called again.
- A document is edited: it counts as a new file and is read again.

**4. No AI at all** for opening the Documents list, search, the kind dropdown, details, Open, Trash or Delete forever.

**5. What goes to the AI.** At most 6000 characters of the document's words. Aadhaar, account, card and phone numbers are masked first (only the last 4 digits are sent; PAN keeps only its pattern). The server keeps only the answer (kind, title, summary, important, private details, safe to delete), never the document text.

**6. Cost.** About $0.0004 per new document (an estimate from the photo scan's real cost and the extra text a document sends), so roughly $0.40 for 1,000 documents, paid once. Check the real figure in `/v1/stats` after the first scan.

## Code map (`app/src/main/kotlin/com/sift/clean`)
- `MainActivity.kt`: the main screen: header, bottom bar, the numbers all pages share, move to trash with Undo, permissions.
- `HomeTab.kt`, `GroupsTab.kt` (categories of one wheel part), `FilesTab.kt`, `CallsTab.kt`, `TrashTab.kt`, `SmallTabs.kt` (Activity, kinds, Settings, Logs), `Sheets.kt` (Review, + Auto): the pages.
- `AppsTab.kt`: every app with cache and Uninstall. `GoogleHome.kt` (third wheel), `GoogleTab.kt` (its lists), `Google.kt` (sign-in, access key, what is on screen), `GoogleApi.kt` (what is asked of Drive and Gmail; plain Kotlin).
- `Kit.kt`, `Widgets.kt`, `Ui.kt`, `Thumbs.kt`: rows, cards and long lists; wheel, swipe pages, switch, tick, segmented buttons; light and dark colours; small pictures. Icons: `res/drawable/ic_*.xml`.
- `ViewerActivity.kt`: one file on the whole screen, with delete, restore and details. `ZoomViews.kt`: the zoomable picture and the swipe pages. `Pictures.kt`: reads a photo from its file.
- `SwipeRow.kt`: a list row that is deleted by swiping. `PhotoGrid.kt`: files as a grid of pictures with check boxes. `Bin.kt`: files to the trash with Undo, and the buttons below a list, for the pages outside the main screen.
- `SheetText.kt`: an Excel file as rows of words, for the AI. `SheetTable.kt` and `OldExcel.kt`: the tables of .xlsx, .ods, CSV, web pages saved as .xls, and .xls from Excel 95 to 2003, with dates and amounts written as Excel shows them (all plain Kotlin). `SheetView.kt`: the table on screen. `PdfView.kt`: the pages of a PDF.
- `AutoTab.kt`: auto delete with its search. `ChatAuto.kt`: the switch of one WhatsApp chat.
- `AutoRow.kt`: the "Auto delete" row of each page.
- `Stock.kt`: what fills the phone, the files behind each part, and the plan of the next clean. `Groups.kt`, `FileGroups.kt` (plain Kotlin): which category a file or app belongs to. `AutoRules.kt`: the "+ Auto" and "Auto delete" rules and what they may move (plain Kotlin). `Feed.kt`: the Activity page. `Scans.kt`: the two AI scans.
- `Scheduler.kt`, `AlarmReceiver.kt`, `BootReceiver.kt`: alarm scheduling. `RunTimes.kt`: when the next run is (plain Kotlin).
- `Cleaner.kt`: one run (sync, then clean), and the background jobs that step in for the alarm. `CleanService.kt`: the foreground service it runs in.
- `CloudMove.kt`: when a file may leave the phone, going on after a break, where a file goes back to, the waiting list, the files opened from the cloud and the list of what is saved there (plain Kotlin, tested against the real server). `Cloud.kt`: the account, the work and its button. `CloudFiles.kt`: hands one file to another app, from the cloud or one that Android does not have in its own list. `CloudService.kt`: keeps it going. `CloudActivity.kt`: the Cloud page.
- `Backend.kt`: HTTP client for the backend (pairing, lookup, thumbnail upload, rules).
- `Sync.kt`: hash, lookup, classify loop (any network, resumable).
- `PhotosActivity.kt`: all photos as a grid (search, kinds, select, trash or delete forever).
- `Audio.kt`: audio scan on the phone, no AI: finds audio files (MediaStore plus the usual call-recording folders), sorts them into Call recordings, Voice recordings, WhatsApp voice notes, WhatsApp audio, Music, Ringtones and Other, and reads call details (number, name, call time) from call-recording file names.
- `AudioActivity.kt`: the audio list: details, play, search, trash or delete forever.
- `Docs.kt`: documents: finds PDF, Word, Excel, PowerPoint and text files, reads their words on the phone (zip and XML readers for Office files, PdfRenderer for page count and the page-1 picture of scans), masks long numbers, and has the backend's AI sort them (bank, bills, ID, tax, medical, study, forwards...). Labels are cached on the phone (`LabelStore`).
- `PdfText.kt`: reads the words out of a PDF with only Java's zip inflater (Tj/TJ text and the fonts' ToUnicode maps, so Hindi works). Android 15+ uses the system's own PDF text reader first.
- `ChatParse.kt` / `ChatImportActivity.kt`: read an exported WhatsApp chat (shared to Swift) and write the sender on each file it names.
- `WhatsApp.kt`: walks the WhatsApp media folders and links files to the chat and sender, from WhatsApp notifications (`WaListener`) or an imported chat. `WhatsAppActivity.kt`: chats (most storage first) and each chat's files with who sent them.
- `DocumentsActivity.kt`: the document list: Sort with AI (and Stop), search title, summary or file name, kind dropdown, details (what the AI says), open, trash or delete forever, with a warning for important or private papers.
- `ServerSync.kt`: sends settings (What to clean, How often, confidence, test mode), the photo list after a scan, and the clean history to the backend; restores settings after a reinstall. History waits on the phone when offline.
- `LabelStore.kt`: on-phone SQLite cache of hashes, labels and restored images.
- `Rules.kt`: clean rules, the automatic kinds, Camera and Screenshots by folder, and the safety limits.
- `WaCrypt.kt`: opens a `.crypt15` backup with its key, in pieces, and the queries that turn it into names (plain Kotlin). `WaBackup.kt`: stores the key, reads new backups (also a job every 6 hours). `WaBackupActivity.kt`: the set-up screen.
- `WaAuto.kt`: auto delete per WhatsApp chat, what goes and what stays (plain Kotlin).
- `WaNames.kt`: phone number to saved name (plain Kotlin). `WaContacts.kt`: reads the contacts for it, when allowed.
- `WaTitle.kt`: chat, sender and "group or person" from a WhatsApp notification (plain Kotlin).
- `Engine.kt`: AI clean, restore, trash purge (7 days), and the old test mode.
- `Gallery.kt`: MediaStore listing, thumbnails, SHA-256 and the speed test.
- `CleanLog.kt`: simple file log.
