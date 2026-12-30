# SquigMatch Windows checkpoint · 30 December 2026

**Resume in the c11-notices worktree on `local/c11-notices`.** Find it with `git worktree list`.
The last code commit is `43cf01f`. This checkpoint supersedes the resume instructions in the older handoff.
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

Earlier local commits cover C11 preparation, Qt shutdown, B14, backup restore and the optional Java archive.
The existing Preview-Restore-CDS build predates all four commits above. **Rebuild the Python worker as well
as the Kotlin app** before testing these changes in a package. The previously staged C5 worker lacks the
new bridge calls. Use `py -3.10 packaging/build_compose_desktop.py` for the fresh package.

## Evidence and gaps

- B4 passed five focused Python converter checks and the shared ConverterFlow tests. No real downloads.
  Cancel discards a pending result. Already running downloads may finish.
- B12 passed the edit and fit/export bridge tests in a fresh child interpreter. The parent suite skips
  these tests when selected directly. Run the BridgeInSubprocess wrapper for full coverage.
- B13 passed the shared ListenController tests with simulated calls. No real audio playback was checked.
- B15–B16 passed two focused Python tests and 39 shared Compare tests. Desktop and Android Kotlin compilation passed.
  Verify selection, right-click, the actual file picker with a bad file between two good ones, local and
  mixed-kind stacks, reference variants and the layout on a narrow screen. Check stale state after engine restart.
- Full regression and a new packaged self-test remain outstanding. Earlier test totals belong to older commits.
  No physical devices were accessed. Keep device testing simulated unless separately authorised.

## Pick up here

1. Review the open checks above, then start **B17** in [the task list](new-windows-app.md#b17-browse-row-actions-s-sensitive-user-data).
   Browse currently shows static star and Mine icons. Add accessible row actions, Source and Target, and
   `list_toggle_entry`. Preserve the loaded measurement. Check saved negative IDs, index variants and list refresh.
2. **B18** adds Save to the support dump, preset search and Edit in editor on a write preview.
   Dismiss the old plan without writing. Require a fresh confirmation for any later write.
3. **B19** handles resume and display changes. Stop playback, release only idle links and preserve busy writes.
   Test duplicate messages and engine restart using simulators.
4. **B20** adds a bounded, scrubbed error log, visible startup notices and Open log folder.
5. **C11** still needs release-file comparison and the separately approved GitHub trial. **C12** is optional
   after 9.2.0. The [roadmap](roadmap.md) and [earlier handoff](handoff-2026-12-30.md) give background.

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
