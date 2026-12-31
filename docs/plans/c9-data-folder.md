# C9 · Can the new Windows app share Qt's data folder?

29 December 2026. Compared 9.1.2, 9.1.3 and this branch (`a642f0e`) on throwaway copies. No app code changed.

**Recommendation: give the new app its own folder, `%APPDATA%/SquigMatch`, and copy the Qt data in once (C10).** Do not share `~/.squigmatch` while 9.1.x may still be installed.

## What was found

- **One app after the other: compatible.** Ten kinds of data were changed in turn by the old and new versions (EQ history, band colours, saved lists, presets, comparisons, slot names, remembered slots, APO outputs, `ui.json`, device backups). Both versions then read the same content, and nothing was moved aside. File versions are unchanged. All three versions also read a copy of a real folder identically, and reading changed no files.
- **Both apps at once: 9.1.x loses saves.** It writes five files without the lock this branch uses. This branch running twice lost nothing.

| Store | 9.1.2 with this branch | This branch twice |
|---|---|---|
| EQ history (limit 30) | 14 of 24 kept | 24 of 24 |
| Band colours | 26 of 50 | 50 of 50 |
| Slot names | 19 of 50 | 50 of 50 |
| Remembered slots | 23 of 50 | 50 of 50 |
| APO outputs | 26 of 50 | 50 of 50 |
| Lists, presets, comparisons, `ui.json` | 50 of 50 each | 50 of 50 each |

  This was a stress test with saves milliseconds apart. Normal use would lose far less, but silently. 9.1.3 was checked on the last three unlocked files and also lost saves.
- **Device undo differs.** This branch keeps a copy of what a restore replaced, marked `"kind": "restore"`. 9.1.2 and 9.1.3 ignore the mark and pick that copy as the last backup, so "Restore last backup" there could write the wrong EQ to a device.
- **Old versions drop raw band type codes.** 9.1.2 does not read the new `code` field in backups (from the code, not run on a device).
- **No name clash.** The new app's own files are `settings.json`, `themes.json`, `window.lock` and its show request. Qt uses `ui.json`.

## Proposed rules

1. Order: `-Dsquigmatch.home`, then `SQUIGMATCH_HOME`, then `%APPDATA%/SquigMatch`.
2. Development runs use a temporary folder.
3. Offer to copy the trial folder (`SquigMatch-desktop-trial`). Never move or delete it.
4. C10 copies from Qt's folder and only reads it. Leave out caches, locks and `device-backups` made by another version unless the user asks.
5. Sharing one folder can be looked at again when Qt is retired.

Cost: after the copy, changes made in one app do not appear in the other.

Not tested: both real windows open on one folder, the installed app, and a device restore on hardware.

## Built, 29 December 2026

The user chose the app's own folder. `DataFolder.kt` holds the rules above. An installed app uses `%APPDATA%/SquigMatch`; a run from the source uses `SquigMatch-dev` in the temporary folder.

### Different versions: one folder, one number

Not a folder per version: every update would start empty or need another copy, and changes would split between copies. Not a file per version either: the same problem, per file.

`data-folder.json` holds `format` (the whole folder's format, now 1) and `app` (the last version that used it).

| What opens the folder | What happens |
|---|---|
| Same version | Nothing extra |
| Another version, format known | The user's files are copied to `backups/<other version>/` first. The three newest managed copies stay. Legacy copies are retained |
| A version older than the format | It says so and ends. Nothing is changed |
| No mark, or a damaged one | A copy goes to `backups/unknown/`, then it is used |

Copies hold presets, lists, settings, themes, history, comparisons, colours, slot names and remembered slots. Downloads are left out, and so are device backups, which are never rewritten.

**When to raise `DATA_FORMAT`:** only when an older version could misread or damage what this one writes. A new file or a new optional field does not need it. The step that converts the old format belongs in `prepareDataFolder`, after the copy, and must not go on if the copy failed.

Going back to an older version keeps the current data as long as the format is the same. Use [Restore backup](../../windows-preview/README.md#restoring-a-backup) in Settings. Selected files are staged and restored on the next launch.

New automatic backups include a file inventory for rotation. Unmarked copies and folders with
extra files are left alone. The import record travels with the other JSON files. The
[packaged coexistence check](windows-qt-retirement.md) uses separate disposable folders.
