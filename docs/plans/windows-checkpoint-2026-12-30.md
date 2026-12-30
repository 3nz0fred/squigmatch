# SquigMatch Windows checkpoint · 30 December 2026

**Resume in the c11-notices worktree on `local/c11-notices`.** Find it with `git worktree list`.
The C12 icon experiment is `65d0ef6`. The C11 packaging and documentation commit is `698205e`, following the B17 to B20 checkpoint at `a3b102a`.
This checkpoint supersedes the resume instructions in the older handoff.
Work is local only. No release, upload, tag, remote workflow or merge was requested.
Leave other worktrees alone. Check status and recent history before changing anything.

## Direction

Compose for Desktop is replacing Qt. Keep new interface work in Compose and reuse the Python engine.
The Qt application remains the fallback until the replacement has been verified and retirement approved.
B12 moved the edit limits into the shared engine so both interfaces agree. The preview does not require Qt.

## Saved changes

| Item | Commit | What is in the source |
|---|---|---|
| B4 | `c9c612e` | Windows and Android Settings can build a 711 ↔ 5128 converter. Download checks run inside each worker. The candidate needs explicit acknowledgement before installation. |
| B12 | `bdb1144` | Edit fitted cells in Match. Shared validation, read-only preferences and a revision check for stale edits. |
| B13 | `455acd4` | Choose signals and local audio from desktop Match and EQ editor. Settings shares the choice. |
| B15–B16 | `43cf01f` | Compare selection with Ctrl and Shift, stack to Match, right-click curve actions, multi-file import, converter action and variant changes in place. |
| B17 | `ee084ac` | Browse changes Favourites and Mine without loading a curve. Source and Target use the existing load paths. |
| B18 | `ee084ac` | Search saved presets, save a support dump and open the planned EQ in the editor. A new write needs a new preview. |
| B19 | `ee084ac` | Coalesce Windows resume and display messages, reset Listen, release idle Bluetooth links, request presence and cap the graphics cache again. |
| B20 | `ee084ac` | Show startup failures and open the log folder from Settings. The 256 KiB log omits exception messages, worker output and request data. |

Earlier work includes C11 preparation, the Qt shutdown fix, B14, backup restore and the optional Java archive.
The older Preview-Restore-CDS and C5 workers lack the new calls. A fresh local distributable is under
`android/desktop/build/compose/binaries/main/app/SquigMatch`. Rebuild both parts with
`py -3.10 packaging/build_compose_desktop.py`. Run packaging and Gradle tests **sequentially**.
Rebuilding a jar during a render run produced archive read errors. The separate run cleared them.

## Evidence and gaps

- B4 passed five focused Python converter checks and the shared ConverterFlow tests. No real downloads.
  Cancel discards a pending result. Already running downloads may finish.
- B12 passed the edit and fit/export bridge tests in a fresh child interpreter. The parent suite skips
  these tests when selected directly. Run the BridgeInSubprocess wrapper for full coverage.
- B13 passed the shared ListenController tests with simulated calls. No real audio playback was checked.
- B15 and B16 now have coverage for two good files around a bad one, local stacks, mixed-kind rejection,
  reference variants, Ctrl and Shift selection, right-click actions and clearing stale controls on restart.
  The first new mouse test clicked a duplicate label in Find similar. It now targets the left pane.
  The Listen picker had wrapped the output bar. Compact spacing and fewer decorative icons restore one row at 1440 by 900.
- B17 passed the bridge tests for negative saved IDs, stale labels, variants and unchanged loaded sides.
  The packaged worker also passed a synthetic Browse, favourite, Mine and idle resume sequence.
- B18 uses a recording transport to check zero writes on edit and one write after another preview and confirmation.
  The file picker tests exercise a failed save and cancellation.
- B19 uses simulated Windows messages, an idle transport and an active lease. The Listen test covers restart
  followed by resume. No physical sleep cycle, Bluetooth reconnect or audio playback was tested.
- B20 tests cover a missing packaged worker, log size, omission of private text and an unusable log path.
- The fresh packaged self-test passed with a temporary home, 85 imports, idle audio, window creation,
  catalogue, a synthetic fit within 0.00 dB and shutdown. No installed copy was changed.

## Regression at `ee084ac`

- Python 3.10 finished with **2,156 passed and 107 skipped**. The bridge child wrapper also passed separately.
  Direct APO tests now clear their write flag on fixture teardown, as the worker does after each call.
  The updater checks passed in their original order. An incomplete inherited Git setting broke the temporary
  repository tests on the first run. For the clean rerun, the test process used `GIT_CONFIG_COUNT=0` and
  `GIT_ALLOW_PROTOCOL=file`. No repository or global Git configuration was changed.
- Gradle passed all three tasks. Android had 396 passes, shared desktop had 546 passes and one skipped
  opt-in EQ timing benchmark, and Compose desktop had 313 passes. The final run reused the unchanged
  Android and shared results and reran the desktop tests.
- The package and both regression suites used simulated data or temporary homes. No physical device
  testing, remote trial, release or integration into another branch took place.

## C11 local verification, 30 December 2026

The local installer is `dist/C11-verified/SquigMatch-Desktop-Setup.exe` (124,421,351 bytes).
It retains the source version **9.2.0-beta.5**. It is a local test build with newer code than the
published beta. The installed preview and the existing Qt downloads have separate identities.
The folder also contains `components.json` and `local-verification.json` with the inventory and
local SHA-256 values. Generated files stay outside Git.

- The clean Python build imported 85 modules. The Java 17.0.21 image has 10 Java modules and
  61 JARs, including the two SquigMatch modules. The exact audit also found 21 third-party
  engine imports and two adjacent files, the Skiko DLL and ICU data. No notice entries were missing
  or unused. It checked the Skiko checksum, Java licence files and the engine copy of the notices.
- Installation and upgrade both matched all 396 input files, including the three documents.
  Both installed self-tests passed. The installer refused a folder containing the current app.
  Upgrade and uninstall left a running app alone. Upgrade removed a stale JAR. Uninstall preserved
  the test data and a user file. The existing app and its data passed the before and after checks.
  The temporary preview registration was removed. The standalone candidate check repeated the cycle.
- 101 focused tests passed across notices, the installer, the engine package, Windows profiling,
  release workflow definitions and the updater. Earlier full regression totals above belong to B20.
  The new exact audit was run directly with the locked build interpreter on the completed image.
  The build command also includes it automatically after packaging.

### Repeating the checks

Use a Windows test account without an existing preview installation. The installer test uses temporary
folders, a synthetic catalogue and disabled device scans. It temporarily registers the preview for the
current user. Run these steps sequentially using the toolchain below.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/build_compose_desktop.py
py -3.10 packaging/build_preview_installer.py --out dist/C11-verified --test
```

For an existing trusted local candidate and the exact image it was built from, use this command instead.

```powershell
py -3.10 packaging/build_preview_installer.py --test-only dist/C11-verified/SquigMatch-Desktop-Setup.exe --app android/desktop/build/compose/binaries/main/app/SquigMatch
```

Omit `--app` when the matching build folder is unavailable. That still checks the installed documentation,
notice coverage and lifecycle. It cannot establish a byte match with the program files from the build job.
The exact audit can also be run separately with Python 3.10 and the build's PyInstaller installed,
using `packaging/check_preview_notices.py` with the distributable or installed folder as its argument.

## C12 icon comparison

The optional Windows image at `dist/C12-verified/Compose` comes from the same C11 distributable.
The sibling `SquigMatch-Desktop-Setup.exe` retains the local version 9.2.0-beta.5. Both builds are
unpublished. The installer, `icons.json`, `components.json`, `local-verification.json` and six PNG
comparison sheets are local outputs. The original image and installer still match their C11 hashes.

| Measurement | C11 bytes | C12 bytes | Reduction |
|---|---:|---:|---:|
| Core icon JAR | 878,084 | 74,595 | 91.50% |
| Extended icon JAR | 37,768,805 | 184,258 | 99.51% |
| Both icon JARs | 38,646,889 | 258,853 | 99.33% |
| Complete application | 308,027,728 | 269,639,692 | 12.46% |
| Inno installer | 124,421,351 | 90,634,608 | 27.16% |

The tool scans JVM references in every packaged application JAR and follows references from retained
classes. It preserves all 13 support classes, resources and notices. It keeps the 66 Rounded and five
auto-mirrored Rounded icons used here. All 71 matched the production Kotlin imports. Retained class
bytes were unchanged. Only the two JARs and the launcher classpath changed among 393 files.
Repeated image builds were byte-identical. Installer compression and metadata can vary between runs.

The desktop suite ran with the smaller libraries replacing the originals on the runtime classpath.
314 desktop tests passed. Android and shared Gradle results were reused. The icon test reran against
the final deterministic image. It loads the original JARs separately, compares all 71 icons at 100%,
150% and 200% in both layout directions, and checks for blank cells. All 426 comparisons matched.
21 focused Python tests passed. Both installers tested during C12 passed the C11 lifecycle checks,
including 396 matching files after install and upgrade. The temporary preview was unregistered.
Device scans stayed disabled.

### Reproduce C12

Start with the standard Windows distributable. Use a fresh output path each time. Run from the
worktree root with Python 3.10, JDK 17, Android SDK and Inno Setup 6. Use a test account with no
installed preview for the last command.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/trim_preview_icons.py dist/C12-new/Compose
py -3.10 -m pytest -q tests/test_trim_preview_icons.py tests/test_preview_notices.py tests/test_preview_installer.py
Push-Location android
.\gradlew.bat --offline :desktop:desktopTest -PiconPreview=dist/C12-new/Compose
Pop-Location
py -3.10 packaging/build_preview_installer.py --app dist/C12-new/Compose --out dist/C12-new --test
```

The standard build and Android still use the full dependencies. Recompute the subset from each new
build. If icons ever use dynamically constructed class names, add explicit retention and coverage
before adoption. Recheck the selector if a dependency changes the Material icon package structure.
This experiment measures disk and installer sizes only.

## Pick up here

1. The local Compose implementation covers the roadmap through B20. For hands-on review, try the native Windows
   multi-file picker, check keyboard and screen-reader access to Browse, and test a real display change.
   Keep all device access simulated unless separately authorised.
2. **C11** is verified against the local installer. The remaining evidence needs a separately approved
   GitHub trial and the actual candidate from that run. Check the same revision, asset name, version,
   installed documentation and job results. Local hashes identify this build only.
   **C12** passed locally. Enabling it for normal builds remains an optional decision after 9.2.0. See the [task list](new-windows-app.md), [roadmap](roadmap.md)
   and [earlier handoff](handoff-2026-12-30.md). Keep the Qt fallback until retirement is approved.

## Local checks

Use Python 3.10, JDK 17 and the Android SDK. Run the following in PowerShell from this worktree.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 -m pytest -q tests/test_bridge.py::BridgeInSubprocess
py -3.10 -m pytest -q
Set-Location android
.\gradlew.bat testDebugUnitTest :shared:desktopTest :desktop:desktopTest
```

Check the actual exit status and test reports. A clean checkout alone says nothing about test results.
