# SquigMatch Windows checkpoint · 30 December 2026

**Current handoff** Start with the [2 January local audit](windows-qt-parity.md). See [Qt retirement checks](windows-qt-retirement.md). All five Tests jobs and all three builds passed at `d0dd5bf`. The [runtime cleanup fix](windows-qt-retirement.md#runtime-cleanup-and-trial-at-d0dd5bf) is local. The earlier checkpoints below describe their own builds.
**31 December checkpoint.** Read the [individual engine log](windows-engine-log.md),
[native allocation control](windows-graphics-lifetime.md) and [40 interaction cycles](windows-endurance.md).
Keep the 64 MiB graphics cache and label-first diagnostic lookup. Check repeated window creation
and the remaining tab-switch delay separately. Earlier profiling used the slower lookup.

**31 December follow-up.** The [first frame and interaction results](windows-first-frame.md)
cover parallel icon and font preparation, the Compare chart fix and the decision to keep the
64 MiB Skia cache. The latest local installer is `dist/Windows-Frame/SquigMatch-Desktop-Setup.exe`.

The Windows packaging default changed in `5e6cd31`. The later [JVM measurements](windows-jvm.md)
cover the startup memory increase and updated Windows defaults. The earlier JVM preview is at
`dist/Windows-JVM/SquigMatch-Desktop-Setup.exe`. Older C12 measurements below use the original JVM settings.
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

The original comparison image at `dist/C12-verified/Compose` comes from the same C11 distributable.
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

### Windows default verification

The default image was rebuilt with the existing staged engine after switching to full icons and
back. It measured 269,639,691 bytes. The only difference from the timed reduced image was the
repacked Skiko runtime JAR and its launcher reference. Its entries had identical contents.
The local Inno installer at `dist/Windows-default/SquigMatch-Desktop-Setup.exe` measured
90,636,690 bytes. Install, upgrade, refusal while running, self-tests and uninstall passed.
Both file comparisons matched all 396 files. The native Gradle MSI and EXE built from the same
image. The MSI file table confirmed both reduced sizes. Neither native installer was run.

87 focused Python tests and 314 desktop tests passed, including the icon comparison against the
new default image. Gradle reused Android and shared results (396 and 546 passes respectively,
one shared benchmark skipped). The full Python suite was not repeated for this packaging change.

### C12 performance

The reduced icon libraries are now the default for Windows Compose packages. The benefit is
smaller downloads and installations. There was no consistent startup improvement, and the reduced
build used more memory during these measurements. JVM settings were unchanged.

| Metric | Full median | Reduced median | Median paired change |
|---|---:|---:|---:|
| First frame (ms) | 2,443 | 2,453 | +10 |
| Ready (ms) | 2,994 | 3,025.5 | +27.5 |
| Working set at 8 s (MiB) | 376.5 | 399.3 | +22.7 |
| Private bytes at 8 s (MiB) | 486.4 | 601.9 | +112.0 |
| Sampled peak working set through 8 s (MiB) | 405.7 | 423.2 | +18.3 |
| Sampled peak private bytes through 8 s (MiB) | 508.9 | 618.5 | +111.5 |
| Working set at 25 s (MiB) | 377.5 | 400.3 | +22.5 |
| Private bytes at 25 s (MiB) | 489.5 | 602.3 | +112.2 |

[Raw measurements](c12-startup-memory.csv) include a warm-up pair (0) excluded from the summary.
The 12 measured pairs alternated launch order. Only the last four stayed open for 25 seconds.
Each run used a new offline profile with 800 synthetic entries, two cached measurements, updates
off and device scanning disabled. Both images came from the same build. The harness checks that
other files and launcher settings match. Ready requires a responsive window, frame, engine,
catalogue and usable UI. The reduced build reached ready sooner in four of 12 pairs.
Paired changes are medians of reduced minus full within each pair.

Memory sums the process tree including the worker. Working sets can count shared pages more
than once. Private bytes measure committed memory and should not be added to the working set.
Both were higher in all 12 pairs at eight seconds. These are repeated launches on one machine
with warm filesystem caches. They do not establish reboot-cold performance or long-term usage.

Separate diagnostics launched both versions from the same path in full, reduced, reduced,
full order with JVM GC logging. The last reported heap capacity at a GC pause was 30 MiB in
both full runs and 138 MiB in both reduced runs by shutdown at about 25 seconds. Heap growth
could account for much of the difference in private bytes. A separate longer pair logged
collection near 30 seconds with capacities of 30 and 34 MiB respectively. At 38 seconds that
pair still showed 380 vs 420 MiB working set and 486 vs 521 MiB private bytes. The sample is
too small to establish a steady-state difference. These diagnostic runs are excluded above.

### Reproduce C12

Run from the worktree root with Python 3.10, JDK 17, Android SDK and Inno Setup 6.
Use a test account with no installed preview for the installer check and fresh output paths.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
py -3.10 packaging/build_compose_desktop.py
py -3.10 -m pytest -q tests/test_trim_preview_icons.py tests/test_profile_windows.py tests/test_preview_notices.py tests/test_preview_installer.py
Push-Location android
.\gradlew.bat --offline :desktop:desktopTest -PiconPreview=android/desktop/build/compose/binaries/main/app/SquigMatch
Pop-Location
py -3.10 packaging/build_preview_installer.py --out dist/C12-new --test
```

For timing comparisons use Python with psutil and build the full image once. Make a separate
reduced copy from that image to keep all other inputs identical. Run the final command to
restore the normal image after profiling.

```powershell
py -3.10 packaging/build_compose_desktop.py --full-icons
$full = "android/desktop/build/compose/binaries/main/app/SquigMatch"
py -3.10 packaging/trim_preview_icons.py --app $full dist/C12-pair/Compose
py -3.10 packaging/profile_icons.py $full dist/C12-pair/Compose dist/C12-pair/results.csv
py -3.10 packaging/build_compose_desktop.py
```

Gradle trims the Windows image during `:desktop:createDistributable`. Use `-PfullIcons=true`
for the diagnostic build. Android and development classpaths keep the full dependencies.
If the app starts constructing icon names dynamically, add explicit retention and coverage.
Recheck the selector if a dependency changes the Material icon package structure.

## Pick up here

1. The local Compose implementation covers the roadmap through B20. For hands-on review, try the native Windows
   multi-file picker, check keyboard and screen-reader access to Browse, and test a real display change.
   Keep all device access simulated unless separately authorised.
2. **C11** passed on the local installer and the [GitHub trial candidate](windows-engine-log.md#github-trial)
   from `4afe5b9`. Use the digest for the corresponding build. The two installers have the same version.
   **C12** is enabled locally. The [JVM follow-up](windows-jvm.md) covers the initial heap, startup and repeated fits. The [extended interaction check](windows-first-frame.md) covers Browse, charts, editing and Compare. See the [task list](new-windows-app.md), [roadmap](roadmap.md)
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
