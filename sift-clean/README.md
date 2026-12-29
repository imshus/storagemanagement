# Swift

An Android app that cleans the photo gallery on a schedule. It is written in Kotlin and has no external libraries.

## What works now
| Part | Status |
|---|---|
| Permission setup screen | Done |
| Scheduled job while the phone is locked | Done. Tested once on Android 16 |
| Restart the schedule after a reboot | Done. Not tested |
| Gallery scan and speed test | Done. No results recorded yet |
| New screen design | Design only, in `design/`. Sample data. Not in the app yet |
| Older design preview | `preview/index.html`, kept for reference |
| Image classification and backend | Not started. See `HANDOFF-BACKEND.md` |

## What you need
- Git
- JDK 17 or newer
- Android Studio, or the Android SDK with platform 36
- An Android phone or tablet (Android 8 or newer)
- Python 3 (only for the design preview)

## Setup

### 1. Get the code
    git clone https://github.com/kookie001/sift-clean.git
    cd sift-clean

### 2. Tell Gradle where the Android SDK is
Create a file named `local.properties` in the project folder with one line. Use your own path:

    sdk.dir=C:/Android/Sdk

Android Studio creates this file for you when you open the folder.

### 3. Build the app
Windows:

    gradlew.bat assembleDebug

macOS or Linux:

    ./gradlew assembleDebug

The APK is created at `app/build/outputs/apk/debug/app-debug.apk`.

### 4. Install the app
1. On the phone, turn on Developer options and then USB debugging.
2. Connect the phone with a USB cable and run:

       adb install -r app/build/outputs/apk/debug/app-debug.apk

If Google Play Protect blocks the app, turn off "Scan apps with Play Protect" on the test phone. This happens because the app asks for access to all files. Turn it on again after testing.

### 5. Allow the permissions
Open the app. In the Setup section, allow every item until each one is green:
- All files access
- Battery unrestricted
- Notifications and gallery
- Exact alarms

### 6. Test the scheduled job
1. Tap **Create test files**.
2. Set **Start in** to 2 minutes and tap **Start schedule**.
3. Lock the phone and wait 3 minutes.
4. Unlock it and tap **Refresh** in the Log section.

The test passed if the log shows `locked=true` and `moved=20 failed=0`.

## Screen design
The current design is in `design/`. It is a web page that looks and behaves like the app. All names, files, apps and numbers are sample data.

    python design/nocache.py

- http://localhost:5191/swift-3.6.html shows the phone.
- http://localhost:5191/mobile.html fills a small screen with the app.

The server does not let the browser keep old copies, so a refresh always shows the latest design.

### What the design has
| Area | Behaviour |
|---|---|
| Bottom menu | Home, Trash, Cloud, Settings |
| Home | Three tabs: Phone, WhatsApp, Google. No app name at the top |
| Storage card | Total, one straight bar and tiles, from the largest to the smallest, with file count and size |
| Apps | A tile under Phone. Search, total cache with **Clear**, then **Installed** or **Highest cache** |
| App actions | Installed apps: clear cache and delete. System apps: clear cache only |
| Cloud | Files saved to the cloud, with filters: All, Photos, Videos, Docs, Audio. **To phone** brings files back. No delete here |
| Upload | A progress card with percentage, file count and size, and a ring on each file |
| Photos, videos and documents | Grid by day. Documents show a page preview. Check box at the top left |
| Selecting | Some items: **Move to cloud** and **Delete**. Select all: **Move to cloud** only |
| Search | Voice notes and WhatsApp documents (by person or group), apps, and auto delete. Not on photos or videos |
| Show and hide | A small arrow on the storage card, auto delete, groups, people and each date |
| Auto delete | Switches for kinds of files, groups and people, with search |
| Files | PDF and sheet files open inside the app |
| Trash | Restore deleted files within 7 days |
| Theme | Light and dark. Navy and gold colours. Switch in Settings |

### Design rules
- The user is a busy adult, 30 to 50 years old. Keep screens clear and easy to read.
- Camera photos are never deleted.
- Keep text short. Use calm motion.

### Not real yet
- The Google tab shows sample numbers only. Its tiles do not open anything.
- Cloud upload, deletion, cache clearing and search work on sample data in the page only.

### To check before building the real app
- Android does not let an app silently clear the cache of other apps. Each app may need its settings page, and clearing all cache needs a system permission screen.
- Android does not let an app delete system apps.

## Backend work
Read `HANDOFF-BACKEND.md`. It describes the data flow, the API, what to store and the accuracy check.

Suggested order:
1. Agree on the API.
2. Build a mock server, so app work can continue.
3. Add the image classification service.
4. Measure accuracy on a labelled test set before any file is deleted.

## Project files
All app code is in `app/src/main/kotlin/com/sift/clean`. The design is in `design/`.

| File | Purpose |
|---|---|
| `MainActivity.kt` | App screen |
| `Scheduler.kt`, `AlarmReceiver.kt`, `BootReceiver.kt` | Scheduling |
| `CleanService.kt` | Runs the job in the background |
| `Engine.kt` | Moves files to trash and empties old trash |
| `Gallery.kt` | Reads the gallery and measures speed |
| `CleanLog.kt` | Log file |

## Rules
- Do not add API keys or passwords to the code or the APK. Use environment variables on the server.
- Do not use real personal photos for testing.
- Work on a new branch and open a pull request.
