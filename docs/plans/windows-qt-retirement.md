# Windows Compose readiness for Qt retirement

## Hosted Compose trial on 1 January 2027

All five [Tests jobs](https://github.com/3nz0fred/squigmatch/actions/runs/53068617304) passed at
`3f39f4c` on `engine/beta`. The [manual trial](https://github.com/3nz0fred/squigmatch/actions/runs/53071257724)
passed desktop, Windows and Android. Publication was skipped.

| Item | Verified value |
|---|---|
| Desktop archive | Artifact `18373991719`, 90,170,206 bytes |
| Archive SHA-256 | `dbf6a945c9acc9d87b54223b1b10a741811e184ea16b3091b6a3d920c44360a1` |
| Installer | `SquigMatch-Desktop-Setup.exe`, 90,652,476 bytes, Preview `9.2.0-beta.5` |
| Installer SHA-256 | `0c48aa78b2d92dced6f711be09ef786dd028f46c27502ee68407168e92a5f176` |

GitHub compared all 396 installed files with the build twice. The downloaded archive matched
GitHub's digest. Local install, self-tests, running-app guards, upgrade, removal and four
migration launches passed. Upgrading from trial `52889187510` removed two paths, added two and
changed four files in place. All 396 files then matched a clean install. The existing app and
data were unchanged. Both installers have the same version. The new executable is unsigned.
A signed update between different versions and interrupted setup recovery remain separate checks.

Keep Qt available while the remaining checks are open.

## December local evidence


| Area | What was verified |
|---|---|
| Updates (C7) | `ac0c694` restricts the updater to `SquigMatch-Desktop-Setup.exe`. The other installer, portable app and CLI can be in the same release. Refusing a different filename preserves the verified download. Existing tests cover cancellation, changed files, simulated busy writes and failed starts. |
| Migration (C10) | `899f74a` treats an unreadable, malformed or newer saved import record differently from a missing record. It leaves the record and saved items alone. A restored valid record allows startup without replaying deletions. |
| Backups (C9) | `7052165` records filenames in new automatic copies. Rotation preserves unmarked legacy folders and skips copies with unexpected contents. Trial data no longer brings queued restores or staged updates into the new folder. Extra copies can take additional disk space. |
| Browse (B17) | `713186c` checks the spoken names of Favourite, Mine, Source and Target, Tab order between them, Enter on Favourite without loading the row and Escape to dismiss the panel. |
| Fitting | `dde527e` removes early rounding of range statistics and band history. On an 11-band fit the final poll could still show the error before polishing. It now carries the final response, error and history. The test compares the Qt table writer on the same arrays with the bridge values across seven ranges, including values near rounding and colour thresholds. This checks the numbers, not pixel layout. |
| Packaged migration | `d42bf59` exercises the default installed folder selection, saved data copy, version backup, damaged record and side-by-side use. Details below. |
| Compare (A1, B15) | `cb51be9` verified two indexed curves retained their IDs through save and reload. Both source and target stacks matched the Qt workspace on all 500 points for the median, coverage, envelope and standard deviation. Local files can be stacked while loaded but must be reopened after restoring a set. |
| Test isolation | `9ec97ee` confines the staging test to its own files. An earlier parallel run reported a staged file changed. The path test and twelve staging checks then ran together with an untouched neighbouring test file. No administrator prompt was used. |

## Local installer and migration

The local preview is `dist/Windows-Compose-Readiness/SquigMatch-Desktop-Setup.exe`, version
`9.2.0-beta.5`, 90,647,781 bytes. It includes the production changes through `dde527e`.
It was built offline using the existing engine environment checked against the dependency lock.
The SHA-256 for this local build is
`db7c375440de47cc9307939702c49a978dc3251b7e397ab4c6ad33d8412408a7`.

The bundle audit checked 85 engine imports. Installation and upgrade each matched all 396
files and passed the installed self-test. Setup refused a folder containing the current app.
The installer and uninstaller respected the running preview, and cleanup preserved the current
app and user data. This is a same-build upgrade rehearsal.

To exercise the packaged image after building from the checkout, run the following from the root.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/check_preview_migration.py --with-qt
```

The test redirects the Windows app-data folder and Java user home to a disposable profile.
It checks the old files' bytes and timestamps on three launches. It verifies the profile,
theme selection, defaults, favourites, presets, history and comparisons. Between launches it
uses the bundled worker protocol to fit, edit and save an EQ. The window is closed for these
worker calls. A version marker change exercises the backup path. A damaged import record
does not revive a deleted preset. The fourth launch keeps Qt open offscreen and confirms the
two preset lists stay independent. Omit `--with-qt` for just the first three launches.

A separate native Windows chooser check used the packaged picker class with two temporary
files containing spaces and a Unicode character. Both paths matched and cancel returned no files.
The expected Unicode name was built in Java after the console launcher converted a command-line
character. This check did not use the user's files.

## Local verification

| Suite | Passed | Skipped |
|---|---:|---:|
| Full Python suite, standard test home | 2,189 | 109 |
| Generated single-file fallback | 817 | 140 |
| Engine and bridge with Android's pinned NumPy and SciPy on Windows | 124 | 92 |
| Android JVM | 396 | 0 |
| Shared desktop | 547 | 1 |
| Windows desktop with packaged icons | 318 | 0 |

The complete fallback run preceded the final stack test and staging isolation change.
Both affected modules passed again with a freshly generated script. The final full package
run passed in 22m 32s. It used the suite's own disposable app home. An earlier attempt with
an explicit disposable home failed the Qt test that checks the default test folder name.
Gradle ran offline without the build cache. The shared skip was the optional timing benchmark.

## Local recovery and migration checks on 1 January 2027

The separate local installer in `dist/Windows-Restore-Check` includes the restore fix at
`45a1164`. The GitHub trial above predates that fix. This offline build used the existing
engine environment checked against the dependency lock. The executable is 90,650,226 bytes.
SHA-256 `eba3d3ef35c8b65445be5f6937d6f9571b427f4743cea6804bf0378d39ad4936`.

* **Restore.** Two regression tests reproduced a missing check on the stored backup inventory.
  Restore now compares the names of the data files when queuing the copy and before applying it.
  It also records an inventory for the queued copy. Legacy copies without an inventory remain
  readable. This checks file membership and JSON parsing. It cannot detect every content change.
* **Library.** The packaged image passed the original four launches plus five additional launches
  using a separate synthetic library. The test compared 129 presets including an existing local
  one, 256 list entries across IEMs and headphones, 30 EQ history entries and 16 saved sets.
  A missing file stopped a queued restore before replacement. Repairing the staged copy allowed
  restore and a simulated interrupted undo resumed. Qt file bytes and modification times stayed
  unchanged. The test stages the directories directly. JVM tests cover queuing and cancellation.
* **Installer.** Each install, upgrade and repair passed the self-test and matched all 396 program
  files. Rerunning setup repaired a missing runtime. With the app directory missing, setup
  refused to overwrite the launcher. A fresh install after setting the damaged folder aside
  preserved its contents and the disposable settings. See [recovery steps](../../windows-preview/README.md#if-a-preview-upgrade-stops-partway-through).
  This simulates incomplete files without cutting power or terminating a live installer.
* **Scaling.** Offscreen scenes at 100%, 125%, 150% and 200% exercised Library, Browse actions,
  keyboard focus and dismissal, Compare saved sets and adding a band, undoing it and checking
  that Redo becomes available. Each scene started at its own scale.
  Live changes between displays and screen-reader announcements remain unverified.

* **Offscreen review.** With empty catalogues at 100%, the main windows were 1440 by 1152.
  Qt Browse used a separate 1440 by 900 window. Compose presents the same filter categories in
  an overlay. Match places target adjustments on the left and fit controls on the right.
  Compare keeps similar results beside the graph. The editor opened with five flat bands in
  the Compose fixture and no bands in Qt. Verify those defaults with a real saved manual EQ.
  A false recovery warning in the test came from the fake engine returning an object for the
  saved-set list. The corrected empty list opened without a warning.
* **Local suites.** 113 focused Python tests passed. The offline Gradle run passed 396 Android JVM,
  547 shared and 321 desktop tests with one optional shared benchmark skipped. After adding
  the empty catalogue case, all 28 tests in the affected desktop class passed again. Earlier
  complete Python results above apply to the December code.

To repeat with a matching packaged image from the repository root, use disposable profiles.
The installer harness refuses to replace an existing installed preview.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/check_preview_migration.py --with-qt --library
py -3.10 packaging/build_preview_installer.py --test-only dist/Windows-Restore-Check/SquigMatch-Desktop-Setup.exe --app android/desktop/build/compose/binaries/main/app/SquigMatch --repair
```

## Proposed transition and rollback

Keep both installers available until the acceptance checks below are complete. Preserve the
download names used by existing updaters.

| Consumer | Asset to preserve | Transition |
|---|---|---|
| Windows Compose | `SquigMatch-Desktop-Setup.exe` | Offer alongside Qt. Change the recommended download only after approval. |
| Installed Qt | `SquigMatch-Setup.exe` | Keep the original installer and independent data while rollback is needed. |
| Portable Qt | `SquigMatch.exe` | Keep the standalone format for existing updaters pending a separate retirement decision. |
| Python GUI | `SquigMatch.py` | Keep the script usable until its support period is decided. |
| Command line | `squigmatch-cli.exe` | Preserve the CLI and shared engine independently of the GUI decision. |

If migration loses data, setup fails or a critical workflow regresses, pause the switch and
keep Qt as the recommended download. Export any new EQs from Compose where possible, close it
and reopen Qt with its original profile. Changes made after the one-time import stay separate.
Never point both apps at a shared folder. Restore the preview's own backup only in a version that
can read it. Do not replace existing release files to change the default.

## Remaining checks

1. Review the packaged app on a clean Windows installation, including reboot-cold launch,
   taskbar grouping, high DPI transitions between displays and actual screen-reader output.
   Compare populated Match, Browse, Compare and editor views using the same library and fit.
2. Separately qualify real sleep and resume, audio playback, USB and Bluetooth round trips,
   device backup and restore, and Equalizer APO per-output assignment, removal and prompt behaviour.
   The local tests used synthetic data and simulated operations. Hardware and system writes stay out of scope.
3. Before switching the default download, verify an actual approved beta-to-beta signed update
   and rollback on that release path. Local recovery covered simulated missing files. Keep a working fallback for existing users.
   Never substitute a Compose installer for an asset expected by the single-file or portable updater.
4. Decide how long to maintain the legacy installer, portable executable and Python GUI.
   Keep the CLI and engine independent of GUI retirement. Review the proposed transition, rollback
   and migration with a representative library. Obtain explicit approval before retiring Qt.
   Publishing, merging and changing the default release assets are separate decisions.
