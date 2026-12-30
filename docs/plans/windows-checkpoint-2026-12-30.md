# SquigMatch Windows checkpoint · 30 December 2026

**Resume in the c11-notices worktree on `local/c11-notices`.** Find it with `git worktree list`.
The latest code commit is `ee084ac`, following the earlier checkpoint at `7828873`. This checkpoint supersedes the resume instructions in the older handoff.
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

## Pick up here

1. The local Compose implementation covers the roadmap through B20. For hands-on review, try the native Windows
   multi-file picker, check keyboard and screen-reader access to Browse, and test a real display change.
   Keep all device access simulated unless separately authorised.
2. **C11** still needs release-file comparison and a separately approved GitHub trial.
   **C12** is optional after 9.2.0. See the [task list](new-windows-app.md), [roadmap](roadmap.md)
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
