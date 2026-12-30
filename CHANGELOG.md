# What changed

Every version of the app and every change of the design is written down here, the newest first. When something changes, add it at the top in the same commit.

## App 4.0.2 (code 52), 2026-12-30

- Google Play version only: "Allow cleaning" is left out until Google has checked the app. Google keeps that access out of public apps before its check, and only 100 people in total can give it. Connecting still shows how full the account is; a tap on a part opens Google's own page for it. The other two versions stay as they are.

## App 4.0.1 (code 51), 2026-12-30

- Google page, "Google does not let you in?": there is no test list and no weekly reconnecting any more, so both texts and "Send my address" are gone. The help now explains the warning page, a block and the limit on cleaning.
- When Google's page closes too early, Swift says so instead of only "Not connected".

## Google: open for every account, 2026-12-30

- The Google project is **In production**. Connecting no longer needs a place on the test list. Allow cleaning still shows Google's warning page, and until Google has verified the app it works for 100 people in total; the five former testers are counted.
- The home page and the privacy policy that Google asks for are on GitHub Pages (branch `gh-pages`) until the server serves them. `npm run static-pages` in `backend` writes these copies.

## Server: home page, 2026-12-30

The public home page describes the Google connection as app 4.0 does it: connecting first, cleaning as a second step.

## App 4.0 (code 50), 2026-12-30

The new design in the app, and the points from the list of 29 December.

**Cloud**
- **Cloud** is a button of its own in the bottom bar. Files that went to the cloud are shown only there, no longer at their old place in the lists. "To phone" there puts them back into their old folder.
- A panel shows how far an upload or download is, in percent, files and size. Every file on its way has a gold ring that fills.
- All, Photos, Videos, Docs and Audio, by day; Newest or Largest; Select all.

**Home**
- One straight bar instead of the wheel, with a tile for every part: number of files and size. **Apps** has its own tile. **Free** stays.
- Small arrows fold away the tiles, auto delete, every day in a grid, Groups, People and the parts of the auto delete list.
- **Run now** under Schedule starts the same cleanup as at its time.

**Pages**
- Apps: all caches with one round button, Installed or Highest cache, a broom and a trash can on every app.
- WhatsApp: Groups and People in one list, each with its number. Search only where names help: chats, voice notes, documents.
- Documents open as a grid with the first page, the kind in a coloured label, and the name and size below. The list is one tap away.

**In real time**
- New, changed and deleted files show by themselves while a page is open, in every list and in the sizes. Free space is checked every 3 seconds, the sizes and caches of apps every 12 seconds, and an app that is installed or removed at once.
- Space of files that went to the cloud or were deleted for good counts as Free at once. Before, it was counted under Apps for a while.

**Schedule**
- When a phone has held back a cleanup once, the next ones are set like an alarm of the clock app, which a battery saver does not hold back.

**Google**
- Connect first asks only to see how full the storage is. This access is not a sensitive one, so it needs no check by Google once the project there is published; while it is in Testing, only addresses on the test list can connect. Cleaning Drive and Gmail is a second, separate step.
- **Clean without connecting**: Google's own pages for storage, Drive, Gmail and Photos, one tap away, for every account.
- "Google does not let you in?" explains Google's messages and what helps.

## Design `47583be`, 2026-12-29

What the new version of `sift-clean/design/swift-3.6.html` brought, and how the app follows it.

- **Taken over in 4.0:** Cloud in the bottom bar, upload panel and rings, straight storage bar with tiles, Apps tile and Apps page, fold arrows, Groups and People as parts of one list, document grid with label and name, search only in some places, Select all and the order in one line.
- **Different in the app, as decided earlier:** Delete stands next to To cloud also when everything is ticked. Camera files can be deleted by hand. Free space stays on the Phone card. Nothing asks before a move to the cloud. The Cloud page can also delete. Documents can still be shown as a list. Gmail and Photos are one tile, because Google tells their size only together.
- **Not taken over:** the green "on cloud" count in the title bar, because files in the cloud are now only on the Cloud page.

## App 3.9.1 (code 49), 2026-12-29

**Files and lists**
- Select all ticks every file. Before, camera and cloud files were skipped.
- Lists change at once after a delete or Undo; the files are moved in the background.
- Documents are a list, with a button for a grid that shows the first page (PDF) or the first words (Word, Excel, text).
- New: **Duplicates**, files that are exactly the same. One copy always stays.

**Opening files**
- Word files (.docx and .doc) open with their page layout.
- Protected PDF, Word and Excel files ask for their password.
- A file with a missing or wrong ending is recognized by its content; if that is not enough, the readers are tried one after another.

**Cache**
- The broom clears the cache of an app directly and **Clear all** clears every one. This needs a helper that is switched on once under Accessibility. It is in the `usb` version only.
- Apps whose cache cannot be cleared leave the list for 30 days.

**Schedule**
- The clean moves files first and reads new photos with the AI afterwards. Before, a phone that stopped the app during the reading had deleted nothing.
- A run that was cut off starts again. Home says when the phone has stopped one.
- The Trash is emptied after 7 full days, also with the schedule off.

**Builds**
- New flavor `play` for the Google Play bundle: with the notification reader, without the cache helper.

## App 3.9 (48), 2026-12-29
- The cloud button stands next to every Delete, also on categories.
- Camera photos can be deleted by hand, to the Trash with Undo.

## App 3.8 and 3.8.1 (46, 47), 2026-12-28
- New look after the design: gold colours, size beside the title, floating buttons for ticked files.
- Google as the third page of Home: Drive files, large mails and promotions.
- Files in the cloud keep their place with a green cloud; a tap brings them back.
- Photos as a grid with check boxes, one-tap delete with Undo, search in auto delete.
- PDF and Excel files open in the app. Every app with its cache and Uninstall.

## App 3.4 (41), 2026-12-28
- Cloud files are stored in Amazon S3, encrypted. Cloud button on every row.

## App 3.3, 2026-12-26
- Move to cloud, delete without the Trash, delete button on every row.

## App 3.2, 2026-12-26
- Preview on the whole screen, swipe to delete, reliable schedule.

## App 3.0 to 3.0.2, 2026-12-23
- "Swift": new design, categories everywhere, sorting by storage. Fixes for tablets and first starts.

Older versions are in the git history.
