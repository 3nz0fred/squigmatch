# Windows Compose readiness for Qt retirement

## Local acceptance on 2 January 2027

The checks below used the downloaded trial at `7b8e4e0`. Changes to the diagnostics
run outside the shipped application. No new installer is needed for these tests.

| Check | Evidence | Still open |
|---|---|---|
| Setup relaunch | A temporary install waited for the running preview to close, then `/RELAUNCH=1` reached usable search in a new process. The synthetic profile path contained spaces. The band count and 401 file hashes survived. Removing the temporary installation left the existing app and data unchanged. | Same-version setup only. Check the signed updater and recovery across different versions. |
| Keyboard and accessibility | At 100%, 125%, 150% and 200%, the test read back the Java window scale and checked provider discovery, Tab focus, Ctrl+K, Escape and Ctrl+1 through Ctrl+6. The accessibility tree identified exactly one of the six tabs as selected after each switch. | Check live speech, visual layout and moving between displays. Each scale used a fresh process. |
| Existing Qt data | Two launches using disposable copies of selected settings and lists preserved the editor bands and preamp, list entries, comparison data, colours, USB visibility and import records. The original files were byte-identical and temporary profile copies were removed. | Review the appearance and workflow with the owner. The rehearsal covered the fields present in the sample. |
| Preview compatibility | Trial `53230441630` to `53204222394` and back kept an edited preset, editor state, curve colours, fitting limits, USB visibility and the import record. The fixture kept its Qt source unchanged. | This tests profile compatibility between two unsigned builds of the same version. It does not qualify installer downgrade behaviour. |

The combined migration run also passed separate Qt and Compose libraries, the 800-row
index, mixed-library migration, refusal of an incomplete restore, repaired restore and
resumed undo. Each launch must create a fresh trace. The diagnostic rejects a missing
or identical comparison folder. All 129 focused updater, installer, notices, import and
engine packaging tests passed. Device discovery was disabled throughout.

### Repeat with unpacked preview images

Use JDK 17 and two compatible app directories containing `SquigMatch.exe`, `app` and
`runtime`. Keep the preview in the foreground during focus checks. The keyboard diagnostic
uses a disposable app copy and dispatches events inside its own JVM. The migration command
uses synthetic data and closes each preview before opening the next.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
$current = "dist/trial-53230441630/verified-image"
$previous = "dist/trial-53204222394/verified-image"
foreach ($scale in "1", "1.25", "1.5", "2") {
    py -3.10 packaging/check_preview_focus.py $current --scale $scale
    if ($LASTEXITCODE) { throw "Focus check failed at $scale" }
}
py -3.10 packaging/check_preview_migration.py $current --previous-image $previous --with-qt --library
```

## Hosted trial on 2 January 2027

All seven commits through `7b8e4e0` landed on `engine/beta`. All five
[Tests jobs](https://github.com/3nz0fred/squigmatch/actions/runs/53227664355) passed.
The final local runs passed 2,203 Python package tests, 817 embedded-script tests and
1,276 Kotlin tests, with 111, 143 and one skipped respectively. These supersede the
earlier partial reruns in the [feature audit](windows-qt-parity.md).

The [manual trial](https://github.com/3nz0fred/squigmatch/actions/runs/53230441630)
passed desktop, Windows and Android. Publication was skipped. The downloaded desktop
artifact `18438552346` contained the unsigned 9.2.0-beta.5 preview installer.

| File | Bytes | SHA-256 |
|---|---:|---|
| Verified ZIP | 90,290,881 | `e51cbea26eeacc3401dc85d331e051bb528e6ade25ecce3ebef076313ad6d11e` |
| Desktop setup | 90,772,800 | `ddfaa2caa24f053f7ea8213452ea66fd8f657accc71cc850a6e2f49cf02a644b` |

The runner compared 401 files against the build twice. The downloaded installer's clean
payload provided the local baseline. Upgrade and both repair checks reproduced it exactly.
Startup, notices, identity, open-window protection, keyboard checks, 800 sorted rows,
synthetic migration, separate Qt presets, library recovery and uninstall passed.

**Runtime cleanup verified.** Upgrading from trial `53204222394` and reinstalling this
trial both removed a stale JAR, runtime DLL and nested licence folder. All 401 file hashes
matched the clean install. The unrelated file, preset and band count survived, as did a
favourite changed before reinstall. This closes the defect for the incoming installer.
Older setup programs still use their own cleanup rules. Both trials have the same version.
Keep the [signed upgrade and rollback checks](#remaining-checks) open.

## Local audit on 2 January 2027

Read the [Qt dependency and feature audit](windows-qt-parity.md) for the current installer,
migration checks, console separation and workflow comparison. Keep Qt available pending the
[remaining checks](#remaining-checks). The earlier installers below describe different images.

## Runtime cleanup and trial at d0dd5bf

All five [Tests jobs](https://github.com/3nz0fred/squigmatch/actions/runs/53192711442)
and all three [trial builds](https://github.com/3nz0fred/squigmatch/actions/runs/53204222394)
passed at `d0dd5bf`. Publication was skipped. The downloaded installer passed the accessibility
diagnostic, migration, repair and removal. Switching back to trial `53151848198` in place
restored all 396 earlier files but left two bridge DLLs and three licence files. Both trial
installers delete the app configuration before checking it again for runtime cleanup.

Local fix `9e37f2f` removes the runtime first. Both deletions still require the preview
configuration. The ordering test failed before the fix. All 93 focused tests passed afterwards.
The live upgrade test now plants an obsolete JAR, DLL and nested licence, checks that they stay
while the app is open and verifies their removal after close. Fresh install, upgrade and both
repair checks each matched 401 files. The unknown-folder and open-window guards passed.
Uninstall preserved the test data.

| Unsigned Preview 9.2.0-beta.5 | Bytes | SHA-256 |
|---|---:|---|
| Hosted trial 53204222394 | 90,763,121 | `2d7d7f88e4e5f9f4d6c8bb9b736f1af9544c06214ed710fc858536b1fc6c26cd` |
| Corrected local installer | 90,754,831 | `ba42f4d19924318670f21fcb3a68d2fc81c391408a267d60769635e3dba65116` |

The local installer repackages the existing accessibility image. To repeat the lifecycle check
on a Windows test account without an installed preview, use the matching image and installer.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/build_preview_installer.py --test-only dist/Windows-Runtime-Cleanup/SquigMatch-Desktop-Setup.exe --app android/desktop/build/compose/binaries/main/app/SquigMatch --repair
```

A separate disposable test went from trial `53151848198` to `53204222394` to the corrected
local installer. For the reverse step only, a temporary installer paired the corrected script
with the original 396-file payload. Both DLLs and all three extra licence files disappeared.
The older image matched its original hashes and reinstalling the local preview restored the
exact 401-file image. All five launches preserved the synthetic preset and band count, including
the favourite after it was set. Both downloads remained unchanged.

**Rollback limitation.** Cleanup depends on the incoming installer. For the older uncorrected
trial, uninstalling the preview before reinstalling that trial restored the clean 396-file
image in the synthetic check. Do not assume a future older version can read newer profile data.
Keep the [fallback plan](#proposed-transition-and-rollback) until a signed version change
and the [remaining checks](#remaining-checks) pass.

## Local Windows accessibility check

The hosted trial at `418ee3c` lacked `jdk.accessibility`. Local change `ffe76b5` includes the
Windows Java Access Bridge provider and both DLLs. The exact package audit requires them.
Older images remain eligible for fallback inspection. No user settings were changed.

The unsigned local Preview 9.2.0-beta.5 in `dist/Windows-Access-Preview` is 90,754,831 bytes.
SHA-256 `6001c0f63d7fe5dd5a5c6a67812979141728e68fff9eaf3a9a5927ed119cdd8a`.
The offline build checked 85 engine imports and the notices. Four comparisons of all 401 files
passed across installation, upgrade and recovery. Both repair paths, open-window guards,
shortcut identity, removal, the 800-row library and synthetic migration checks passed again.
The focused Python run passed 93 tests.

With a JDK 17 in `JAVA_HOME`, run from the checkout on Windows with the preview in the foreground.

```powershell
py -3.10 packaging/check_preview_focus.py android/desktop/build/compose/binaries/main/app/SquigMatch
```

The diagnostic in `1dcb3a4` compiles a test entry point into a temporary copy, uses the bundled
runtime and engine, disables device scans and sends AWT events only in its own JVM. Three runs
confirmed provider discovery, the accessible IEMs tab gaining focus, Ctrl+K showing actions,
Escape returning focus, Ctrl+2 and Ctrl+1 switching libraries, normal close and cleanup.
It does not enable the bridge, verify speech or exercise the physical keyboard.

## Hosted trial at 418ee3c

All five jobs in [Tests 53149465908](https://github.com/3nz0fred/squigmatch/actions/runs/53149465908)
passed on `engine/beta`. The Windows package had 2,178 passes and 122 skips, the generated script
817 passes and 142 skips, and the Android-version engine 124 passes and 93 skips.
The [manual trial](https://github.com/3nz0fred/squigmatch/actions/runs/53151848198) passed
desktop, Windows and Android. GitHub skipped publication.

| Item | Verified value |
|---|---|
| Desktop archive | Artifact `18407441311`, 90,180,593 bytes |
| ZIP SHA-256 | `224a297511d48fdaab474472859321d54140d294c424f99fc8b18c255a76ba70` |
| Installer | `SquigMatch-Desktop-Setup.exe`, unsigned Preview `9.2.0-beta.5`, 90,662,840 bytes |
| Installer SHA-256 | `209871c5ebbe4dc419895a2463858160740102c5b2048c1c618aaff8e5e9ad32` |

The [desktop job](https://github.com/3nz0fred/squigmatch/actions/runs/53151848198/job/164592614942)
checked 85 imports and compared 396 files against the build twice. The downloaded ZIP matched
GitHub's digest. Installation, upgrade, both repairs and uninstall passed locally. Windows
reported the same ID for the packaged identity setter and Start menu shortcut. Nine migration
launches passed. The installed engine returned all 800 test entries in three sorted pages.

Going from trial `53071257724` to this build, back and forward again reproduced each build's
396 files. Three paths were removed, three added and four files changed in place. The preset,
favourite and default band count survived. Both installers have the same version. Keep the
[remaining checks](#remaining-checks) open before changing the recommended download.

## January desktop review and hosted tests

The [manual Tests run](https://github.com/3nz0fred/squigmatch/actions/runs/53087506090) on
`engine/beta` at `da4417b` passed all five jobs. The package had 2,177 passes and 121 skips.
The generated script had 817 passes and 141 skips. The Android-version engine job had
124 passes and 92 skips. Both Kotlin jobs passed. The following local work was subsequently included in the hosted trial at `418ee3c`.

### Populated windows

Run `py -3.10 packaging/check_preview_views.py` in a Windows checkout with cached Gradle
dependencies. It renders four Qt windows offscreen and passes the same synthetic engine
replies to the desktop Compose test. Open `android/build/preview-views/index.html` to compare
the two apps together or separately. All eight images are embedded. The fixture uses 800
index entries and two generated measurements. Each view is 1440 by 1152 pixels at 100%.

* **Match and Compare.** Both use Test 743 and Test 786. The Match view uses the same 11-band
  fit in both interfaces. Compare draws both traces. The layouts differ, especially the
  placement of the Find similar panel. These are visual checks with a shared engine result.
* **Editor.** The Qt model matched the engine's bands and preamp. Compose displayed the saved
  title and 11 bands, with the preamp shown as -4.4 dB. The initial five-band screenshot was a
  fixture error from writing the EQ after the scene was created. A separate packaged migration
  check compared the saved Qt preamp and both bands, including one disabled band, on four launches.
* **Browse.** The Windows panel now pages through the full sorted set, 300 at a time, preserving
  the original row IDs. The packaged worker returned all 800 rows exactly once across three
  pages. The row actions now sit beside the model details. Filtering or sorting returns to page
  one. Removing the last result on a page selects the last remaining page. Phone controls are unchanged.

### Windows shell and display checks

The packaged identity setter returned `SquigMatch.Desktop.Preview` when queried through the Windows
shell API in a test JVM. The installed Start menu link reported that same ID after installation,
upgrade and repair. Both installer shortcuts declare the ID. Qt uses `SquigMatch.App`.
Confirm actual pinning and grouping on the taskbar separately, including previously pinned links.

In a single offscreen Compose scene, density changes from 150% to 200%, 125%, 100% and back to
150% kept the focused Browse action. Undo and Redo worked across density changes in the
editor. The test changes the Compose density on a fixed surface. Native display messages,
screen-reader speech and physical displays remain outside this check.

### Local installer and fallback

`dist/Windows-Paged-Preview/SquigMatch-Desktop-Setup.exe` is the local preview at `5f76a05`,
version `9.2.0-beta.5`, 90,657,728 bytes. It was built offline with the checked engine environment.
SHA-256 `8969ac72b8e5196e2edbebbb7f72ab6f2c4a168453d136f9d585cf71371adc57`.

The installer matched all 396 files on install, upgrade and both repair checks. All nine migration
launches passed against the installed copy. A separate temporary install went from the January
GitHub trial to the local installer, back to the trial and forward again. Both builds reproduced
their own 396 files byte for byte. A saved preset, the default band count and a favourite changed
in the newer app survived the round trip. Uninstall preserved the test data and the existing app.
Both executables have the same version. A signed cross-version rollback still needs verification.

### Local verification after the Browse change

| Suite | Passed | Skipped |
|---|---:|---:|
| Full Python package | 2,190 | 110 |
| Generated single-file fallback | 817 | 142 |
| Engine and bridge with Android's NumPy 1.23.3 and SciPy 1.8.1 on Windows | 124 | 93 |
| Android JVM | 396 | 0 |
| Shared desktop | 547 | 1 |
| Windows desktop including populated views and bundled icons | 324 | 0 |

The bridge tests run in a fresh interpreter from a parent test. The optional shared benchmark
was skipped. After adding the density transition case, all 31 tests in the affected Windows
class passed, including the populated comparison. The review page generator passed separately.
A copy of the standalone page is beside the installer as `Compare-Qt-and-Compose.html`.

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
   Check the live packaged windows against the populated offscreen review, including visual checks of compact tabs and focus beyond the [packaged scale checks](#local-acceptance-on-2-january-2027).
2. Separately qualify real sleep and resume, audio playback, USB and Bluetooth round trips,
   device backup and restore, and Equalizer APO per-output assignment, removal and prompt behaviour.
   The local tests used synthetic data and simulated operations. Hardware and system writes stay out of scope.
3. Before switching the default download, verify an actual approved beta-to-beta signed update
   and rollback on that release path. Include stale runtime cleanup, profile compatibility and the Qt fallback. Same-version checks used unsigned previews. Keep a working fallback for existing users.
   Never substitute a Compose installer for an asset expected by the single-file or portable updater.
4. Decide how long to maintain the legacy installer, portable executable and Python GUI.
   Keep the CLI and engine independent of GUI retirement. Review the proposed transition, rollback
   and migration with the owner, including the look and behaviour of imported settings. Obtain explicit approval before retiring Qt.
   Publishing, merging and changing the default release assets are separate decisions.
