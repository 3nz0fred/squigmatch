# Windows engine preview · 29 December 2026

The two [portable packages](../../windows-preview/README.md) use the same reviewed fitting code from `b653199`. The app version remains 9.2.0-beta.5. This branch adds opt-in measurements and a packaged check. See the [eight-change review](eq-engine-review-2026-12-29.md) for fit time, memory and accuracy. Those earlier timings exclude GUI startup.

This public preview is a single snapshot based on public beta. Short commit IDs in the development reports identify the original local experiments. Use the ZIP hashes for build identity.

## C3 · portable Compose check

Extract Compose.zip and run `.\Check-SquigMatch.exe --self-test` from the extraction root. This companion handles fixture isolation and observes shutdown from outside the app. The switch belongs to the companion. Running SquigMatch.exe directly uses normal app settings. No Python, JDK, source tree or personal catalogue is required for the packaged check. A visible window opens and closes. Read the JSON result and exit code (0 pass, 1 fail).

The runner creates a disposable profile, disables startup updates and device discovery, directs HTTP proxies to closed loopback, seeds local data and launches the packaged worker import check. The actual Compose window acquires the profile lock and connects to its own bundled worker. After the view model reports catalogue readiness and another frame tick, the diagnostic path loads two cached curves, requests ten peak filters, saves the returned result in the temporary directory and requests normal shutdown. The runner checks the process tree, filter count and SHA-256 prefix of the sorted filters and preamp JSON. This exercises the bridge without clicking the fit controls. No hardware operations are requested. These are application controls, not a system firewall.

| Check | Observed |
|---|---|
| Required data and imports | 83 modules, no audio start |
| Synthetic curves shipped as generator | Pass, `e8f427a39697ba9c`, exit 0 |
| Local 23,864-entry cache, Zero:3 to Zero 2 | Pass, `0f45c6f5f00c8311`, exit 0 |
| Missing bundle | Missing CA file reported, exit 1 |
| Shutdown | Observed child processes exited and disposable profiles cleaned up |

The synthetic digest is a regression baseline from this build. (Since 30 December the self-test compares the EQ curve instead: other processors choose other filters. The packages here still compare the digest, so they can report "Unexpected fit" on a healthy PC.) The real-data digest was recorded before this round. Private caches, device identifiers and local shortcuts are excluded from the packages.

## C4 · startup and memory

[Twenty measurements](windows-startup.csv) on one Windows 11 PC, five fresh and five reused profiles per app. Each app starts a new process for every run. Fresh means an isolated profile populated with the same cached index, targets and measurements. Warm means relaunching against that profile. Launch order alternated each round. The OS file cache was left alone. The Compose check ran first, so these figures cannot establish first launch after reboot. The first Qt launch was particularly slow and remains in the results.

| Profile | App | Responsive median / worst (s) | Ready median / worst (s) | Working set median / max (MiB) | Private commit median / max (MiB) |
|---|---|---:|---:|---:|---:|
| Fresh | Qt6 | 3.071 / 7.268 | 3.128 / 7.436 | 277.36 / 277.61 | 215.15 / 215.39 |
| Fresh | Compose | 2.588 / 2.708 | 3.152 / 3.383 | 448.12 / 452.53 | 847.14 / 852.33 |
| Warm | Qt6 | 3.026 / 3.049 | 3.103 / 3.335 | 277.11 / 277.33 | 215.30 / 215.50 |
| Warm | Compose | 2.580 / 2.661 | 3.127 / 3.207 | 447.78 / 448.78 | 844.86 / 851.08 |

All times below are medians in milliseconds from just before spawning the executable. A dash means that there is no equivalent marker.

| Event | Qt6 | Compose |
|---|---:|---:|
| Main | 342 | 149 |
| Home lock acquired | — | 185.5 |
| Loader shown | 520 | — |
| First composition reaches model start | — | 1,562 |
| Worker created | — | 1,882 |
| Engine modules imported / worker handshake | 1,379.5 | 2,442.5 |
| First main paint event / frame callback | 2,757 | 2,508 |
| Visible full-size window detected | 2,768 | 2,582 |
| Window answers WM_NULL | 3,028 | 2,584 |
| IEM index observed ready | 2,453.5 | 3,109 |
| Ready including response and index | 3,115.5 | 3,148.5 |

Ready is the latest of responsiveness, first paint or frame, engine readiness, catalogue readiness and the UI marker. Qt waits for the loader to disappear. Compose waits for a frame tick after index readiness. This approximates usability and does not measure an actual first search or GPU presentation. Compose's index marker includes delivery to the UI. Qt observes its index after the initial load wait. The two engine markers describe different work.

The runner samples the process tree about every 40 ms plus query time. Eight-second readings sum resident working sets and private bytes for the parent and descendants. Shared resident pages can be counted twice. Private commit is not physical RAM. Median sampled peaks were 279.13 / 472.21 MiB resident and 215.54 / 863.78 MiB private for Qt / Compose. Neither a long idle nor a leak test was performed.

Warm runs originally appended markers to the first run's file. The published CSV selects the events from the matching launch using their original absolute timestamps and recorded launch origin. The runner now clears the trace before each run and rejects negative times. A separate [four-launch confirmation](windows-startup-confirm.csv) passed with that fix and is excluded from the main table.

## Where time and memory go

1. Compose answered 444 ms sooner but reached catalogue readiness plus a responsive frame 33 ms later overall. That small difference is close to the sampling interval. In Compose the median gap from acquiring the lock to first composition was 1,377 ms. Worker creation followed composition by 331 ms, handshake took another 566 ms and the index followed by 658 ms. Try overlapping safe worker startup with UI construction in C5. Keep hardware discovery, updates and writes out of speculative startup. Recheck cancellation and early exit.
2. Qt spent 848 ms between loader display and completion of imports and 901 ms between imports and completing window construction. The interval from index readiness to the loader clearing was 648 ms. Prioritise the existing early-close regression before tuning that transition.
3. Compose used 447.95 MiB resident at eight seconds against Qt's 277.19 MiB. The worker accounted for 117.33 MiB. The remaining roughly 331 MiB includes the JVM, native graphics and other frontend allocations. Median private commit was 844.87 versus 215.22 MiB. Measure heap and native graphics separately over a longer idle period before choosing a heap cap or attributing the difference to a leak.

## Reproduction and limits

Use `Check-SquigMatch.exe --self-test` for the portable test. With both packages extracted side by side and the original offline fixture available, run `Check-SquigMatch.exe . <seed-folder> --runs 10 --csv new.csv` from that folder. Use a new output filename. The seed contains both v9 indices, IEM info, both v1 target caches and the measurements directory with both channels of variant 0 of IEM rows 743 and 786. Arbitrary current indices can give different IDs. The private fixture is intentionally omitted. For the source runner use Python 3.10 with psutil and `python packaging/profile_windows.py` in place of the companion.

The Qt package was rebuilt with PyInstaller. The Compose comparison reuses the packaged runtime and reviewed sidecar, with updated shared and desktop JARs built offline using JDK 17 and Gradle 9.9.2. The companion uses Python 3.10, psutil and PyInstaller 6.22.3. See [build instructions](../../windows-preview/README.md).

The launch checks apply to the portable folders. Installer, signing, clean-machine installation, Android, physical devices and end-to-end migration remain open. The earlier Qt shutdown issue with corrupt data and a slow close handler remains on the [roadmap](roadmap.md). The full application suites were not rerun for this diagnostic change. Next, validate C9 data separation and measure C5 against this baseline before changing startup defaults.
