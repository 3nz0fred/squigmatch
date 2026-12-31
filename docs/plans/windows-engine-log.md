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
The release job has not been run as part of this work. A branch update does not verify a
release candidate, publish a new installer or change the application version.
