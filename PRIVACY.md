# Swift: Privacy Policy

Last updated: 29 December 2026

Swift ("the app") helps you clean your Android phone: it sorts photos, documents and audio, and moves the ones you choose to a trash folder on your phone. This policy explains what the app reads, what it sends, and what is kept.

**Developer:** [Company or developer name]
**Contact:** [contact email]

## What stays on your phone

These are read and processed on your phone only. They are never uploaded, with one exception: files you yourself send with **Move to cloud** (see below).

- **Audio files and call recordings.** The app reads their names, sizes, lengths and dates to group them by person.
- **WhatsApp files.** The app looks at files in the WhatsApp media folders (name, kind, size, date).
- **WhatsApp notifications** (only in the build with the notification reader, and only after you turn on Notification access). The app reads the chat name, the sender's name and the kind of file ("Photo", "Voice message", a document's name) from WhatsApp notifications, to show who sent each new file. Message text is never saved. Notifications from other apps are ignored.
- **Exported WhatsApp chats** that you share to the app. The app reads which file each person sent. Only the file name, chat name and sender are kept; the chat text is dropped after reading.
- **Your WhatsApp backup** (only if you enter its 64-digit key). The app opens the encrypted backup WhatsApp saves on your phone, reads the file name, chat name, sender and contact name for each file, and deletes the opened copy right after. Only file name, chat and sender are kept. Messages are not saved. The key is stored encrypted on your phone, is never sent anywhere, and you can remove it in the app.
- **Contacts** (optional, only after you allow it). The app reads contact names and phone numbers to show a person's name instead of a number in the WhatsApp lists. They are not saved by the app and never uploaded.
- **The size of each app** (optional, only after you allow Usage access). The app reads the names, kinds, sizes and cache sizes of installed apps to show what fills the phone. It does not read when or how you use them. The list is not saved and never uploaded. Without Usage access the Apps page shows the names only.
- **Duplicates.** To find files that are saved twice, the app compares files on the phone. It keeps their paths, sizes, dates and a checksum in its own storage, so later looks are quick. Nothing is uploaded.
- **Passwords of documents.** The password you type to open a protected document is used only to open it. It is kept in memory while the viewer is open and is never saved, logged or uploaded.
- **The cache helper** (only in the version for installing over USB, and only after you switch it on under Accessibility). While you clear caches it opens each app's page in the phone's Settings and taps "Clear cache" there. It looks at pages of the Settings app only, and only while a cleaning runs; it never taps "Clear data". Nothing is saved or uploaded.
- **The trash folder** (`SiftTrash`), the app's local database and its settings.

You can delete all of this by clearing the app's storage or uninstalling it. Files in `SiftTrash` are deleted after 7 days, or when you empty the trash. If you switch on "Delete without the Trash", files you delete are gone at once.

## Google account (optional)

You can connect your Google account to clean Google Drive and Gmail from the app. Nothing is connected until you tap **Connect Google account** and agree on Google's own page. This first step only shows your email address and how full your storage is. Reading and cleaning Drive and Gmail, as described below, needs a second yes (**Allow cleaning**). The rows under **Clean without connecting** only open Google's own pages.

- **What the app reads:** your email address; how much storage your account uses; of your own files in Drive the name, size, type, date, link and whether they are shared, also of those in the Trash of Drive; of mails with large attachments and of promotions older than 6 months the sender, subject, date, size and the first words. The app does not open files or read whole mails.
- **What the app changes:** only what you delete. Files and mails you choose are moved to Google's own Trash, where they stay for 30 days and can be restored. On the page **Trash of Drive** you can restore files, or delete them for good after a question. Mails are never deleted for good.
- **Where it goes:** the phone talks to Google directly. Nothing from your Google account is sent to the Swift server, to the AI or to anyone else. File names, senders and mails are held only while the app is open and are not saved. The phone keeps only your email address and what you allowed. Google Play services holds the access itself; the app never sees your password.
- **Ending it:** **Disconnect** on the Google page ends the access at Google and removes what the phone kept. You can also remove it at https://myaccount.google.com/connections.
- **Google Photos** cannot be cleaned by other apps; the app only opens it for you.

The app's use of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

## What is sent to the Swift server

The app connects to the Swift server (`phoneclean.amitaash.com`) to sort photos and documents with AI.

- **Device registration:** a random install ID and the phone's maker and model (for example "OPPO CPH2213"). The server gives the phone a token. No account, name, email or phone number is asked for, unless you use Move to cloud.
- **Photos you scan** (when you tap Scan; before each scheduled clean; and, after your first scan, new photos when you open the app): a small, reduced copy of each photo, its folder name, size and dimensions, and a fingerprint (hash) of the file. The server asks an AI model what kind of photo it is (for example "good morning wish", "screenshot", "festival greeting") and stores the result: the kind, a short caption, any words seen in the photo, and the fingerprint. **The photo copy itself is not stored.**
- **Documents you sort** (when you tap Sort; and before each scheduled clean, but only if you switched on auto delete for documents or for a WhatsApp chat with documents and agreed that new documents are read): words read from the document on the phone (long numbers such as account or ID numbers are masked first, keeping only the last 4 digits), or, for a scanned page, a reduced image of the first page. The server stores only the result: the kind (for example "bill", "bank", "ID proof"), a short title and summary, and the fingerprint. **The document text and image are not stored.**
- **Your clean settings:** how often to clean, which kinds to clean, and test mode.
- **Clean history:** counts of files moved to trash, restored or deleted, their total size, their kinds and fingerprints. No file names or contents.

### Move to cloud (optional)

You can move files off your phone to your own space in the cloud, and back: through the Swift server into its storage at Amazon Web Services (Amazon S3). This happens only for files you choose with the cloud button, and only once you have made a cloud account. Every account has its own storage; nobody sees the files of another account.

- **What is sent:** the whole file, its name, folder, size, date and kind, and a small picture of it for the list. A file's name can contain a person's name or number (call recordings often do). Photos and videos can contain the place where they were taken.
- **Your account:** your email address and a password. The password and the recovery code are stored only in a scrambled form (scrypt and SHA-256) that cannot be turned back. The email address is used to sign in; no mail is sent to it.
- **How it is protected:** files travel over an encrypted connection (HTTPS). The server encrypts every file, its small picture, its name and its folder (AES-256) before storing them, so Amazon cannot read them. Your email address and each file's size, date, kind and fingerprint are stored as they are. Only a phone signed in to your account can list or fetch your files. The key is kept on the server, so the operator of the server could technically open them.
- **What happens on your phone:** each file is deleted from the phone after the server has checked its copy and Amazon S3 has confirmed that it is stored complete. This goes for camera photos and videos and files on the memory card too. Bringing a file back puts it into its old folder; once the phone has checked it, the copy in the cloud is deleted.
- **Opening files in the cloud:** photos and documents you open there are kept for a while in the app's own folder on the phone, at most about 200 MB, where other apps cannot read them. Signing out deletes them. If you tap **Open**, the app you choose can read that one file. The phone also keeps a list of what is in your cloud, to show it on the Cloud page without a network too.
- **How long they are kept:** until you delete them in the app or bring them back to the phone. An upload that was not finished is removed after 7 days. These files are not sent to the AI and not shared with anyone else.
- **Deleting everything:** Cloud, the menu next to the storage, **Delete account** removes the account and all its files at once. Without the app, write to the contact address above from the email address of the account.

### AI processing

To sort photos and documents, the server sends the reduced photo or the masked document text to OpenAI's API, which returns the kind. OpenAI processes this under its API terms (https://openai.com/policies), which say API data is not used to train its models. Nothing else is sent to OpenAI.

## What the app does not do

- It does not sell or share your data with advertisers. There are no ads and no analytics or tracking libraries.
- It does not upload WhatsApp messages, contacts or the list of your apps. It does not upload your audio, call recordings, videos or WhatsApp files unless you send them with Move to cloud. (Photos and documents in WhatsApp folders are sorted by the AI like other photos and documents, as described above.)
- It does not send anything from your Google account to our server or to the AI.
- It uninstalls an app only when you ask for it and confirm Android's own question.
- It deletes photos and videos taken with the phone's camera only when you choose them yourself; the automatic clean never takes them. The automatic clean also never moves photos the AI recognises as ID cards or documents. It moves personal photos only from WhatsApp chats where you switch on auto delete.

## Automatic clean

The automatic clean is on from the start, and the app says so the first time it opens. Every night it moves wishes, religious images, memes and forwards, festival greetings, food photos and nature photos to the trash. They can be restored for 7 days and are then deleted for good. Everything else (videos, audio, documents, other photos, WhatsApp files, single folders or chats) is cleaned only if you switch on auto delete for it. Which folders and chats you switch on is kept on your phone only. If a clean could not run at its time, it runs the next time the phone or the app starts. You can switch off any kind, change how often it runs, or turn it off on the Home screen.

## Permissions

- **All files access:** to find photos, documents, audio and WhatsApp files in every folder and to move the ones you choose to the trash.
- **Photos and audio:** to list them through Android's media store.
- **Notification access** (optional, notification-reader build only): to read WhatsApp notifications as described above.
- **Contacts** (optional): to show saved names instead of phone numbers in the WhatsApp lists.
- **Usage access** (optional): to show how much space and cache each app takes.
- **Accessibility** (optional, USB version only): for the cache helper described above.
- **Request to uninstall apps:** for **Uninstall** on the Apps page; Android asks you for every app.
- **Alarms & reminders:** to run the scheduled clean at the time you set.
- **Ignoring battery optimization** (optional): so the phone does not stop the scheduled clean.
- **Notifications:** to tell you when a clean has run.
- **Internet:** to reach the Swift server, and Google if you connect your account.
- **Foreground service (data sync):** so a move to the cloud goes on when you leave the app. A notification shows it and can pause it.

## Keeping and deleting data

Sorting results (kind, caption, title, fingerprint) are kept on the server so the same photo or document is not sent to the AI twice. To have your phone's data deleted from the server, write to the contact address above with the app's device ID (shown in Settings). Files in the cloud are kept until you delete them or your account, see Move to cloud.

## Children

The app is not meant for children under 13 and does not knowingly collect their data.

## Changes

If this policy changes, the new version will be posted here with a new date.
