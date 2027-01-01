# Windows engine log · 31 December 2026

The following changes descend from `a9679c2` on `engine/beta`. Each row identifies an individual
commit. The build on disk at this checkpoint is the 9.2.0-beta.5 Windows preview through
`70cd65e`. The version alone does not distinguish local rebuilds.

| Commit | Change |
|---|---|
| `99c6655` | Add the Compose installer job to the release workflow. |
| `96263fd` | Record job checks, EQ tolerance and pending decisions. |
| `c6dabb8` | Handle branch names containing slashes in the backup tool. |
| `f2ee0d1` | Document the Windows preview and check notices. |
| `278218e` | Bound Qt shutdown when startup checks stall. |
| `b540ed5` | Add mouse zoom, pan and chart inspection. |
| `3637de5` | Queue backup restore from Settings. |
| `64327d6` | Add optional local Java archive training and verification. |
| `c9c612e` | Add rig converter review on Windows and Android. |
| `bdb1144` | Validate fitted EQ edits and reject stale rows. |
| `455acd4` | Add Listen source selection. |
| `43cf01f` | Support stacked and multiple imports and Compare variants. |
| `7828873` | Record the checkpoint before B17. |
| `ee084ac` | Add Browse actions, device preview actions, resume handling and startup error logging. |
| `a3b102a` | Record B17–B20 verification. |
| `698205e` | Check the frozen worker, installer and upgrade contents. |
| `c62afdf` | Record local C11 checks. |
| `65d0ef6` | Select referenced icons and compare renders. |
| `e96535c` | Record the size and rendering comparison. |
| `5e6cd31` | Enable the reduced icon set in Windows packages. |
| `7f67b45` | Adjust JVM startup and measure repeated fits. |
| `70cd65e` | Prepare title resources earlier and handle absent Compare bounds. |

## Follow-up commits

| Commit | Change |
|---|---|
| `1941bd0` | Index the preceding 22 changes in order. |
| `c1b1c38` | Compare idle graphics cache release against a timed control. |
| `fc0de69` | Record 20 full interaction cycles and native object counts. |
| `222709a` | Check long UI waits with two further ten-cycle trials. |

The [native investigation](windows-graphics-lifetime.md) supports keeping the existing cache
policy. The [endurance results](windows-endurance.md) show stable context and surface counts
and explain the cost of locating controls in the probe. These changes are documentation
and measurements only. The local installer still corresponds to `70cd65e`.

The full Python preflight passed 2,177 tests with 107 skipped. An earlier attempt passed
2,170 with the same skips, but seven temporary repository tests hit a missing Git environment
value. The release tests passed separately. Running the identical 2,284 collected cases with
the release tests first passed. Test order sensitivity remains unresolved. No system Git
settings or tests were changed. The offline Gradle check succeeded with existing results
for 396 Android, 547 shared and 315 desktop tests, plus one skipped shared benchmark.

The [Windows checkpoint](windows-checkpoint-2026-12-30.md) lists the outstanding verification.
See the [first-frame report](windows-first-frame.md) for initial graphics measurements.
## GitHub trial

On 31 December 2026 both manual runs used `engine/beta` at `4afe5b914e615228277c19660a08a1cc0a602254`.
[Tests](https://github.com/3nz0fred/squigmatch/actions/runs/52889153116) failed in two jobs. The package passed 2,165 tests with 119 skipped.
The engine and bridge job passed with 92 skips in 216 cases. The isolated script hit two import
errors and the Ubuntu desktop suite failed five locking and four layout assertions.
[Release dry run](https://github.com/3nz0fred/squigmatch/actions/runs/52889187510) passed all three build jobs. Publication was skipped.

The [desktop job](https://github.com/3nz0fred/squigmatch/actions/runs/52889187510/job/163736760001)
checked the frozen engine and the notices against the build. All 396 files matched on install
and again after upgrade. Both installed self-tests passed on the hosted Windows runner.

| Candidate | Value |
|---|---|
| Installer | `SquigMatch-Desktop-Setup.exe`, SquigMatch Preview 9.2.0-beta.5, 90,651,984 bytes |
| Installer SHA-256 | `05042c3b014692953d1507aad3b2c251a7737c91d36fe55a76c123d6b8317936` |
| Desktop artifact | `18298068645`, 90,169,552 bytes, one-day retention |
| ZIP SHA-256 | `7b5741d752fc6bc6466af7078196a57afd0e58b93e453c211958335b1df6e205` |

The downloaded archive matched GitHub's digest and contained just the installer. A separate
local `--test-only` run compared the installed notices, privacy guide and licence with source
twice and checked notice coverage. Only the runner had the matching full build image.
The installer refused a folder containing the current app. Upgrade and uninstall respected
the running preview. Upgrade removed a stale program file and both self-tests passed.
Uninstall preserved user files and settings. The existing app and data were unchanged.
Local checks used disposable profiles with scanning disabled. C11 is complete for this candidate.
No release, merge or physical device testing took place.

## Local follow-up after the trial

- `00f4419` moves desktop tests to Windows for file locks and system fonts. Android and shared
  tests stay on Linux. All nine failures passed on Windows. The uncached run passed 314 with one
  optional skip. A repeat with the local packaged icons passed all 315.
- `daa7c71` handles two source-only packaging modules during isolated script discovery.
  Copying helpers into the script test folder exposed a missing source data directory, so that
  experiment was reverted. All 73 focused source checks passed and isolated discovery succeeded.
- `219fd83` isolates the catalogue test's mock. Restoring the entire environment on Windows
  lost empty values and broke Git in a later temporary repository test. The two-test reproduction
  failed before the fix. All 46 catalogue and release checks then passed in the original order.

## Local CI verification, 31 December 2026

The interrupted single-file log had no final result. A fresh full run completed successfully.
All local checks used Windows with device scanning disabled and Qt offscreen.

| Check | Passed | Skipped | Details |
|---|---:|---:|---|
| Isolated generated script | 817 | 139 | 956 cases in 20m 36s, including two source-only module skips |
| Source package | 2,177 | 107 | Normal pytest order in 22m 40s, no reordering needed |
| Engine and bridge | 124 | 92 | Workflow test list with cached NumPy 1.23.3 and SciPy 1.8.1 |
| Android unit tests | 396 | 0 | Local JVM |
| Shared desktop | 547 | 1 | Timing benchmark skipped |
| Windows desktop | 314 | 1 | Optional packaged icon check skipped |
| Windows desktop with local packaged icons | 315 | 0 | Separate repeat using the existing local image |

The generated script suite had already copied its tests before `219fd83`. A fresh isolated copy
with that change passed all 31 catalogue tests and skipped both packaging-only modules as expected.
The Gradle test tasks ran offline without the build cache. Workflow routing was checked locally.
The Linux jobs still need hosted confirmation, as does the Windows runner with its system fonts.
The original GitHub Tests run at `4afe5b9` remains red. No new workflow, push, merge, release or
physical device access occurred. The next hosted run required approval.

## Hosted follow-up

The approved five-commit update advanced `engine/beta` to `87d1d8e`.
[All five jobs passed](https://github.com/3nz0fred/squigmatch/actions/runs/53026177935),
including desktop on Windows and the isolated script.

Nine more commits took the branch to `3f39f4c`. All five Tests jobs and all three builds passed. See the [January trial](windows-qt-retirement.md#hosted-compose-trial-on-1-january-2027) for hashes and the upgrade comparison.

## Local follow-up after the January trial

The [local recovery report](windows-qt-retirement.md#local-recovery-and-migration-checks-on-1-january-2027)
records the new backup inventory check (`45a1164`), mixed library (`12762bd`), installer recovery
(`1dce5f9`), scale checks (`87bb940`) and empty catalogue review (`8bd576b`). These changes
postdate the hosted trial. All seven commits reached `da4417b` on `engine/beta`.
[All five Tests jobs](https://github.com/3nz0fred/squigmatch/actions/runs/53087506090) passed.

## Local desktop review

The [paired review and installation results](windows-qt-retirement.md#january-desktop-review-and-hosted-tests)
cover the taskbar ID (`285b5b8`), saved editor check (`c54a4e6`), populated renders (`eb0590a`),
Windows Browse paging (`5f76a05`), live density test (`de1d2ef`) and offline review page (`3f1221d`).
These seven commits reached `engine/beta`. The [verified trial at `418ee3c`](windows-qt-retirement.md#hosted-trial-at-418ee3c) passed all three builds and skipped publication. Keep Qt available while acceptance is pending.

## Local accessibility follow-up, 1 January 2027

`7b3b152` records the hosted trial. `ffe76b5` includes Java Access Bridge in the Windows image.
`1dcb3a4` adds the [local Windows accessibility check](windows-qt-retirement.md#local-windows-accessibility-check). The offline installer passed four 401-file comparisons.
Keep Qt available pending clean-machine, screen-reader, hardware and signed update acceptance.
