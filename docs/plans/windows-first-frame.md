# Windows first frame and extended interactions, 31 December 2026

## First frame

On top of the [Windows JVM settings](windows-jvm.md), launch an IO coroutine after the home
lock and before service setup. It decodes the multi-size title icon and resolves the default
text and monospace fonts. The window reads the same synchronised caches. Composition, native
window operations and drawing remain on the UI thread. The first frame marker is unchanged.
No splash screen, placeholder or additional class archive is involved.

[Six warmed pairs](windows-frame.csv) compare the packaged app before and after this change,
alternating order with a fresh 800-entry synthetic profile on every launch. Pair zero is a
warm-up and excluded. Times start at process launch. The baseline is the reduced icon build
with the 32 MiB initial heap and C1 compiler. Timings predate the Compare fix below.

| Median | Previous | Parallel preparation | Median paired change |
|---|---:|---:|---:|
| First composition (ms) | 1489 | 1480.5 | -3.5 |
| First frame (ms) | 2244.5 | 2194 | -30 |
| Responsive window (ms) | 2346.5 | 2278.5 | -58.5 |
| Ready (ms) | 2697.5 | 2635 | -40.5 |
| Working set at 8 seconds (MiB) | 368.1 | 366.6 | -1.2 |

The first frame arrived earlier in five pairs. One pair regressed by 201 ms. The small sample
and launch variability limit confidence in the gain. This does not measure screen presentation
or a reboot-cold start. Median paired changes use differences within pairs.

A separate [four-pair trial](windows-java2d.csv) disabled Java2D Direct3D with
`-Dsun.java2d.d3d=false`. The median paired working set fell 18.4 MiB at eight seconds,
but first frame changed by just -1 ms and ready by +6 ms. Keep the existing rendering path.
This setting controls Java2D. The Skia cache experiment below leaves Java2D unchanged.

## Compare regression found during profiling

The first probe accepted ten comparison entries but recorded no plotted series. Identical
synthetic channels reproduce the engine's valid null frequency bounds for zero imbalance.
Empty or unknown-rig charts can also carry a null rig target. The Kotlin decoder rejected
those values and the view model dropped the render result. Both fields now accept missing
values. The shared formatter shows a range only when both bounds are available.
The updated probe waits for ten series with nonempty data before continuing. Earlier trials
without that check are excluded from the graphics comparison.

## Skia and native memory

Keep the 64 MiB Skia resource cache limit. A 32 MiB trial cut idle working set by only 4 MiB
and raised peak working set by 55 MiB. Its private peak was lower but its idle private
commitment was higher. One session per setting is insufficient to attribute every difference to
the cache. The observed trade-off gives no clear reason to change it.

[Interaction results](windows-interactions.csv) use milliseconds for timings and MiB for
memory. The probe confirmed the Direct3D API and read back each cache limit. The first
session used the default and the second set `-Dsquigmatch.gpuCacheMb=32`. Both had Native
Memory Tracking enabled, which adds overhead. Each used an isolated instrumented copy of
the window with the actual packaged JARs and worker. The helper launched with `SQUIGMATCH_NO_DEVICE_SCAN=1`,
updates disabled, loopback-only synthetic measurement URLs and a fresh temporary home.
The test-only runner and its modified entry point stayed outside the installer and source tree.

| Measure | 64 MiB limit | 32 MiB limit |
|---|---:|---:|
| Peak process-tree working set (MiB) | 553.7 | 608.7 |
| Working set peaks by cycle (MiB) | 530, 547, 554 | 479, 609, 550 |
| Peak process-tree private bytes (MiB) | 1022.4 | 966.8 |
| Idle working set (MiB) | 538.1 | 534.0 |
| Idle private bytes (MiB) | 757.6 | 764.5 |
| Synthetic input events | 8853 | 8853 |
| Input queue delay, 99th percentile (ms) | 1.36 | 1.61 |
| UI queue delay, 99th percentile (ms) | 4.87 | 6.68 |
| Worst UI queue delay (ms) | 58.82 | 56.91 |
| UI samples over 50 ms | 4 | 3 |
| Longest GC pause (ms) | 32.86 | 40.91 |

Each session ran three cycles followed by 44 seconds idle. Idle values are medians over the last
four seconds. Each cycle exercised both 1,500-entry catalogues, Browse search and clear, fits
with 50 and 20 bands requested, drag during fitting, marker movement, full-screen chart zoom
and reset, EQ editing, wheel, knobs, add/remove, bypass, undo/redo, tone sliders, faders,
a ten-curve comparison, hide/show and clear. The synthetic IEM fit returned 41 filters and
the headphone fit 20. All 36 band drags changed the model. Both processes and their children
exited cleanly with no reported exceptions or out-of-memory errors.

Synthetic mouse events went to the window's event queue. Timings include the probe's overhead
and describe queue delays, not GPU presentation latency. The probe also drove some view-model
operations directly. It checked resulting model changes and chart data, without pixel checks
or independent assertions on each intermediate control. No physical input or devices were used.

### What the memory counters show

[Native memory snapshots](windows-native.csv) pair the nearest process sample at each phase
with a JVM summary from the same phase. All memory columns are MiB. Working sets may count
shared pages twice. Private bytes are commitments, not additional resident memory.
The selected JVM categories are a subset of the tracked total. The Java heap column is capacity.

With the default limit, JVM commitment rose from 142 MiB at startup to 192 MiB during the
first comparison and 190 MiB after idle. The code cache grew from 9 to 28 MiB, metaspace from
34 to 44 MiB, and heap capacity from 32 to 44 MiB. GC infrastructure stayed around 42 MiB.
The last collection left about 17 MiB of objects. The worker alone retained 85 MiB of working
set and 130 MiB private. The frontend retained 453 MiB of working set and 628 MiB private.

The difference between frontend private bytes and JVM tracking includes different accounting
and allocations outside HotSpot. These counters cannot isolate Skia, the graphics driver or GPU
memory. They do not establish a leak. A longer trace of native allocations and per-process GPU
memory across repeated window opens would help explain the remaining footprint.

## Verification

The local 90,647,106-byte preview installer passed install, upgrade, both 396-file checks,
self-tests, refusal while open and uninstall. Existing app data stayed unchanged. The normal
Gradle run passed 396 Android, 547 shared and 315 desktop tests with one shared benchmark skipped.
The focused Python run passed 163 tests. The 92 bridge cases marked skipped in the parent
are run by its successful subprocess test. The full Python suite was not repeated.
