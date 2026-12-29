# What changed

Every version of the app and every change of the design is written down here, the newest first. When something changes, add it at the top in the same commit.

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
