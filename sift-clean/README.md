# Swift

An Android app that cleans the photo gallery on a schedule. It is written in Kotlin and has no external libraries.

## What works now
| Part | Status |
|---|---|
| Permission setup screen | Done |
| Scheduled job while the phone is locked | Done. Tested once on Android 16 |
| Restart the schedule after a reboot | Done. Not tested |
| Gallery scan and speed test | Done. No results recorded yet |
| New screen design | Preview only (`preview/index.html`). Not in the app yet |
| WhatsApp storage, call recordings, auto rules, activity history | Preview only, with sample data |
| Image classification and backend | Not started. See `HANDOFF-BACKEND.md` |

## What you need
- Git
- JDK 17 or newer
- Android Studio, or the Android SDK with platform 36
- An Android phone or tablet (Android 8 or newer)
- Python 3 (only for the screen preview)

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

### 7. See the new screen design (optional)
    python -m http.server 5190 --directory preview

Open http://localhost:5190. All numbers and names there are sample data.

The preview shows:
- **Home:** two storage wheels, Phone and WhatsApp. Swipe or use the dots to switch.
- **Storage labels:** tap a label under a wheel to see the files.
- **Auto cleanup:** turn categories on or off, or add rules with **+ Auto**. You can select more than one type.
- **Schedule:** daily, every 3 days, weekly or a custom date and time.
- **Activity (bell icon):** past runs with files scanned, files moved and space freed.
- **Trash:** restore or empty.
- **Settings:** light, dark or system theme, and logs.

## Backend work
Read `HANDOFF-BACKEND.md`. It describes the data flow, the API, what to store and the accuracy check.

Suggested order:
1. Agree on the API.
2. Build a mock server, so app work can continue.
3. Add the image classification service.
4. Measure accuracy on a labelled test set before any file is deleted.

## Project files
All app code is in `app/src/main/kotlin/com/sift/clean`.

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
