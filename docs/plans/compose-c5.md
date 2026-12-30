# C5 · Compose startup and frontend memory

[Windows JVM follow-up](windows-jvm.md) covers later initial heap and compiler changes.

**Later on 29 December:** the desktop default is now G1 with a 256 MiB heap and four JVM-visible processors. In a three-cycle interaction run it peaked at 638 MiB for the whole app, against 1,203 MiB with 512 MiB, with no heap errors and similar UI delays. One session per setting. Measurements below predate this.

Local experiment on Windows against the [C4 preview](engine-beta.md) at `8b7e8f3`. Use the local Engine-C5 folder. The tracked ZIPs still contain C4. The Qt executable, Compose runtime, Python worker and fitting code are unchanged. Only the Compose desktop and shared JARs changed. No hardware operations, online data, installer or release.

## What changed

After the home lock and restart hooks, start only the selected match model before window construction. Its existing IO dispatch wakes the sidecar. If the first state needs no settings write, start the index read on IO before returning to the UI thread. Otherwise preserve the normal saved-defaults sequence. The initial state remains available if indexing fails. Re-index, other lazy tabs and Android keep their existing entry points.

Background device presence and Quick-Load wait for index success, failure or five seconds. Opening Device EQ explicitly retains its own refresh. Cancellation stops the delayed task. Updates start after restart handlers are registered.

## Measurements

Same [runner](../../packaging/profile_windows.py), 23,864 cached IEMs, automatic update checks and discovery disabled, new processes, alternating launch order. Each round includes five fresh seeded homes and five relaunches per app. The OS cache stayed warm. Timings start before process creation. The first Qt main paint and Compose frame callback are different UI events. Responsive means a full-size window acknowledged WM_NULL. Ready includes a responsive window, engine, index and UI transition. No typed search or GPU presentation timing. Index measures UI observation, not the end of Python parsing.

[Original C4](windows-startup.csv) · [Early worker with deferred background checks](c5-early-worker.csv) · [Final C5 with index overlap](c5-startup.csv) · [Paired Compose control](c5-paired.csv)

Medians in milliseconds and MiB. WS and private bytes are process-tree sums at eight seconds. Peaks are medians of sampled per-launch maxima. Shared pages may count twice. A roughly 40 ms sampling interval plus query overhead can miss short peaks. Private bytes measure commitment, not physical RAM.

| Run | UI | Worker start | Engine | Frame | Responsive | Index | Ready | WS | Private | Peak WS | Peak private |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C4 | Compose | 1,882.0 | 2,442.5 | 2,508.0 | 2,584.0 | 3,109.0 | 3,148.5 | 448.0 | 844.9 | 472.2 | 863.8 |
| C4 | Qt6 | — | 1,379.5 | 2,757.0 | 3,028.0 | 2,453.5 | 3,115.5 | 277.2 | 215.2 | 279.1 | 215.5 |
| Early worker | Compose | 491.0 | 1,072.0 | 2,652.5 | 2,732.0 | 3,218.5 | 3,268.5 | 450.3 | 848.7 | 473.3 | 863.3 |
| Early worker | Qt6 | — | 1,426.5 | 2,904.5 | 3,075.0 | 2,552.5 | 3,273.0 | 277.2 | 215.0 | 279.7 | 215.8 |
| C5 | Compose | 448.5 | 1,003.0 | 2,445.5 | 2,513.0 | 2,879.0 | 3,032.0 | 448.0 | 848.2 | 472.2 | 864.8 |
| C5 | Qt6 | — | 1,284.0 | 2,622.0 | 2,862.5 | 2,323.0 | 2,970.5 | 276.8 | 215.1 | 279.6 | 215.8 |

| C5 profile | App | Responsive median / worst (ms) | Ready median / worst (ms) | WS median / max (MiB) |
|---|---|---:|---:|---:|
| Fresh | Compose | 2506 / 2521 | 2987 / 3100 | 450.64 / 451.89 |
| Fresh | Qt6 | 2834 / 3008 | 2981 / 3043 | 276.82 / 277.57 |
| Reused | Compose | 2642 / 2763 | 3258 / 3382 | 447.48 / 449.58 |
| Reused | Qt6 | 2880 / 6200 | 2960 / 6201 | 276.86 / 277.31 |

The Compose worker completed its handshake before the first composition marker in 10/10 final launches. It arrived 1,439.5 ms earlier than C4. That did not remove 1.44 seconds from startup. The final frame, state delivery and UI still determine readiness. Against the earlier C4 session, Compose readiness improved by 116.5 ms (3.7%) while unchanged Qt improved by 145 ms. The difference cannot be attributed to C5 alone.

The final Qt warm outlier at 6.201 s is retained. Local preview folder preparation overlapped that round. A separate initial Qt attempt reached the UI at 9.185 s but missed the required index marker. The runner rejected that incomplete attempt and restarted the series. No timestamps were inferred.

A small same-session control compared the two Compose packages in alternating order (C4 first in pairs 1 and 4, C5 first in 2 and 3). Each version reused its own previous fresh home in pairs 2 and 4. C4 to C5 readiness in ms was 3199 to 2948, 3050 to 3014, 2950 to 2936 and 3197 to 3233. Median paired saving was 25 ms. Three of four pairs favoured C5, but only one win exceeded the usual polling interval. Treat the earlier engine handshake as established and the end-to-end speedup as inconclusive. Keep the change local for now.

## Frontend memory

The median C5 frontend working set was 330.73 MiB, excluding the worker at about 117.4 MiB. This was effectively unchanged from C4 at 330.61 MiB. The whole app used about 62% more resident memory than Qt. No memory settings were changed.

[Separate 45-second memory samples](c5-memory.csv) · [JDK probe](../../packaging/profile_compose_memory.py)

One separate idle run per version enabled JVM Native Memory Tracking. The first probe overlapped the tail of an offline build. Readings are illustrative. At eight seconds C4 committed 271 MiB of Java heap while C5 committed 34 MiB in the probe, a difference absent from typical timed runs. At 45 seconds both committed 54 MiB of heap, used about 15 MiB, committed about 103 MiB for G1 GC, 40–41 MiB for metaspace and 16 MiB for generated code. JVM tracked commitment was about 241 MiB. Frontend private bytes were 528 MiB for C4 and 511 MiB for C5. The gap includes memory outside JVM tracking and differences in accounting. It cannot identify graphics allocations or demonstrate a leak. Heap used can include uncollected objects.

Next, time state delivery, layout and first interactive search on the UI thread, particularly for reused profiles. Measure native graphics allocations separately before changing JVM limits. Keep device safety and data isolation checks in the preview plan.

## Validation and reproduction

127 focused offline tests passed with zero skipped, covering startup, defaults, retry, cancellation, single-instance handling, worker recovery and close guards. The packaged synthetic fit and the cached 10-band result matched C4, with 83 imports and clean shutdown. A second launch on an occupied temporary home recorded two main entries, one lock, one worker handshake and no second sidecar. Real device behaviour, a complete regression suite and Android runtime remain unverified.

From a Windows checkout with the original cached fixture, Python 3.10, psutil and JDK 17, use the following commands. OUT must be a new folder. The disposable profiles disable scans and update checks and route ordinary HTTP requests to loopback.

```powershell
python packaging/profile_windows.py PAIR SEED --runs 10 --csv new.csv
python packaging/profile_compose_memory.py PAIR SEED "$env:JAVA_HOME/bin/jcmd.exe" OUT
```

## Follow-up, 29 December 2026: clean-up pause and first EQ editor opening

**Softer clean-up (`-XX:+ExplicitGCInvokesConcurrent`): not kept.** The 30-second clean-up pause fell from 24 to 45 ms down to 2 to 13 ms. Without the option, 5 of 17 clean-ups (six of them at 512 MiB) coincided with a UI delay of about 30 to 70 ms. With the option none passed 14 ms. But the Java heap stayed at 114 to 148 MiB after longer use instead of 40 to 77 MiB, and the number of stalls over 50 ms did not improve (3 and 4, against 5 in the paired run). One three-cycle run with the option was slow throughout, with stalls up to 431 ms that the clean-up does not explain, so its timings are not used.

**First opening of the EQ editor: Java loads about 365 classes on the UI thread.** That is roughly 140 of 360 ms of busy time in a sampled run. The rest is building and laying out the whole page in one go. Later openings load almost nothing.

| Test copy | Longest UI block, first opening | Later openings | First frame after start |
|---|---|---|---|
| As it is (4 runs) | 186 to 199 ms | 40 to 82 ms | 2.27 to 2.65 s |
| Editor classes loaded in the background first (2 runs) | 145 and 160 ms | 46 to 66 ms | no change |
| Archive of Java's own classes (2 runs) | 182 and 188 ms | 40 to 92 ms | no change |
| Archive of all classes (1 run) | 133 ms | up to 74 ms | 1.55 s |

The archive of all classes (60 MB) works only in the folder where it was made. After the folder was moved, Java ignored it and the app ran as before. It would have to be made on the user's PC.

**Proposed fix:** load the editor's classes in the background shortly after start-up, then draw the graph first and the side panels one frame later. The second half is not tested. The archive is a separate candidate, mainly for its one second at start-up.

**Open:** one of eight timed interaction runs stopped because only four of six EQ balls moved, with today's settings. A repeat of 42 drags all worked. The cause is not known.

## EQ editor opening, built 29 December 2026

The graph is drawn first and the side panes are filled one frame later (`EqEditorWidePage`). The phone layout is unchanged.

| Longest UI block, three alternated runs | Before | Now |
|---|---|---|
| First opening | 224 to 234 ms | 120 to 139 ms |
| Later openings | 61 to 125 ms | 19 to 47 ms |

The work is split, not removed: the first opening is now two blocks about 125 ms apart, the second nearly as long as the first.

**Tried and dropped**

- **Drawing the page off screen on another thread beforehand.** Compose is not safe on two threads at once: a page drawn at the same time lost the label of its Restore button. Don't do this.
- **Loading the classes in the background.** Safe, but it saved only about 20 ms more and needs a list of classes that goes out of date.

**Stalls seen later in the interaction test come from the test itself.** It searches the whole page for the next control, and each search asks Windows for the window's position. They were as common with the change off (12) as on (10) in five runs each. This also explains the scattered stalls over 50 ms in earlier interaction runs, so that count says little about the app.

## Optional local class archive, 30 December

Measured on Windows with the desktop and shared JARs from the restore work (`3637de5`) in a copy of
the C5 runtime and worker. Each launch used a fresh temporary home, the 800-entry synthetic catalogue,
update checks off, device scanning disabled and the same 10-band fit after readiness. Ready is the
latest of responsive window, first frame, engine, index and usable markers. Each test exited cleanly
and matched the reference EQ to 0.00 dB at the reported precision.

| Launch order | Ready, normal (ms) | Ready, archive (ms) |
|---|---:|---:|
| Normal first | 2990 | 2666 |
| Archive first | 2985 | 2739 |
| Normal first | 2973 | 2738 |
| Archive first | 3047 | 2680 |
| Normal first | 2966 | 2660 |
| Archive first | 2997 | 2705 |
| Median | 2987.5 | 2692.5 |

The median improved by 295 ms (9.9%) in this warm-cache session. A static archive used 52 MiB.
Generating it took 22–24 seconds plus training and verification. The earlier one-second estimate
did not repeat here. Short trials of JVM compiler flags gave mixed results, so defaults stay unchanged.
Cold boot, a real library and other PCs were not measured.

After building the ordinary Windows distributable, run
`py -3.10 packaging/prepare_startup_archive.py dist/Preview-CDS` with psutil installed.
Use a fresh permanent destination. The tool copies the package, trains on synthetic data, creates the
archive locally and checks strict loading, missing-file fallback and normal launch from another working
directory. A fresh Gradle package using the local C5 worker passed all three launch checks.
The archive depends on the JAR paths. Regenerate after moving or rebuilding. Keep it out of releases.
