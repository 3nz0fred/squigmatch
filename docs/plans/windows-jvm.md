# Windows Compose JVM measurements

The comparison uses the C12 reduced Windows image with a guarded chart exercise in the package
test. The engine, classpath, icons, GPU cache limit, G1 collector, maximum heap (256 MiB),
processor count (four) and periodic collection interval (15 seconds) stay the same. No CDS archive.
Each launch has a fresh disposable home, updates and device scanning off, an offline 800-entry
catalogue and two cached synthetic measurements. The same temporary application path is used
within a comparison. GC logging is enabled for every variant.

## Default build confirmation

The Windows Compose launcher now includes `-Xms32m` and `-XX:TieredStopAtLevel=1`.
[Six confirmation pairs](windows-jvm-final.csv) used the rebuilt package with and without
those two flags. Order alternated after the excluded warm-up pair. All six pairs reached the
first frame and readiness sooner with both flags. Each also had a lower working set and less
private memory at eight seconds. This comparison happened separately from the four-way trial.

| Median | Previous | Windows default | Median paired change |
|---|---:|---:|---:|
| Engine ready, ms | 1149 | 1120 | -41 |
| First composition, ms | 1651 | 1551 | -107 |
| First frame, ms | 2616 | 2352 | -290 |
| Catalogue ready, ms | 3139.5 | 2763 | -404.5 |
| Ready, ms | 3248.5 | 2844 | -421.5 |
| Working set at 8 s, MiB | 398.7 | 366.2 | -32.4 |
| Private at 8 s, MiB | 597.5 | 474.1 | -123.9 |
| Peak working set through 8 s, MiB | 422.0 | 369.7 | -52.3 |
| Peak private through 8 s, MiB | 615.4 | 476.2 | -140.0 |
| Longest GC pause, ms | 3.40 | 3.97 | +0.56 |

Paired changes take the median of the differences within each pair. Percent changes in the
summary compare the two medians. Ready improved by 12.5% and working set by 8.1%. The worker
was already ready before composition. Most of the improvement occurred by the first frame
and catalogue markers. The higher original memory cluster occurred in all six final pairs,
so the private memory reduction here is larger than in the four-way trial.

## Heap and startup

The original launcher leaves initial heap sizing to the JVM. GC logs showed an early 256 MiB
capacity on this PC. The heap could shrink to around 20 MiB and then grow to 138 MiB at a young
collection with only about 8 MiB occupied. This helps explain the two clusters of private memory
observed after C12. The initial size also sets a floor, so setting it too high can waste memory.
A 48 MiB pilot used more memory than 32 MiB. With 32 MiB the JVM can still grow to 256 MiB.

The compiler trial limits HotSpot to C1 level 1. It avoids profiling and later high-tier
compilation in the Java frontend. That can trade throughput on hot code for earlier readiness.
The Python EQ worker runs in its own process.

[Startup samples](windows-jvm-start.csv) have a warm-up round (0) excluded below, then four
rounds in alternating forward and reverse order. Values are medians. Ready requires a responsive
window, a frame, engine, index and usable UI. Memory includes the worker. Working sets can double
count shared pages. Private bytes measure committed memory. The two measures overlap.

| Variant | First frame ms | Ready ms | Working set at 8 s, MiB | Private at 8 s, MiB | Peak working set, MiB |
|---|---:|---:|---:|---:|---:|
| Original | 2773 | 3444 | 389.0 | 548.2 | 412.7 |
| 32 MiB initial heap | 2734 | 3369 | 375.4 | 483.2 | 403.0 |
| C1 only | 2468 | 2982 | 368.4 | 476.2 | 371.3 |
| Both | 2378 | 2866 | 366.3 | 474.3 | 369.6 |

The original private measurements split between 491–496 and 600–605 MiB. With both settings
they ranged from 473 to 478 MiB. The size of the improvement depends on which heap behaviour
occurs by default. Compare variants within a run. Host load and cache state vary between runs.
These are warm filesystem results from one Windows machine.

## Longer sessions

[Session measurements](windows-jvm-soak.csv) cover one run per setting. The candidate ran first.
Each session loads the two cached curves through the Compose view model, fits ten bands 24 times
and checks three gain edits per fit. It waits 45 seconds after the last cycle without forcing
garbage collection, then runs the standard package fit and checks the resulting EQ before exiting.
The cycle samples include each fit, edits and a 1.5 second wait. Session GC fields include the final
verification fit. The last GC occupancy can include garbage awaiting collection. CPU time sums
sampled process times excluding the worker. It is approximate and excludes gaps between samples.

| 24 cycles | Original | 32 MiB and C1 |
|---|---:|---:|
| Peak working set during cycles, MiB | 656.3 | 455.0 |
| Peak private during cycles, MiB | 925.3 | 612.4 |
| Working set after idle, MiB | 480.0 | 443.3 |
| Private after idle, MiB | 722.5 | 602.1 |
| Worker working set after idle, MiB | 77.6 | 78.3 |
| Longest logged GC pause, ms | 45.8 | 34.4 |
| Last post-GC occupancy, MiB | 14 | 13 |
| Frontend CPU across cycles, seconds | 35.7 | 29.5 |
| Median fit, ms | 1054 | 1478 |

For the combination, median end-of-cycle working sets in consecutive groups of six were
439, 444, 446 and 444 MiB. The last 12 cycles showed no sustained rise. This cannot rule out
leaks on longer workloads or describe a full user catalogue. The first session began from a
newly copied image and took 8.69 seconds to start vs 3.01 seconds for the second. Startup
comparisons use the warmed launches above exclusively.

The [12-cycle repeat](windows-jvm-repeat.csv) reversed the order and added the heap-only
configuration. Each session had another 45 seconds of idle time.

| 12 cycles | Original | Heap only | Both |
|---|---:|---:|---:|
| Peak working set during cycles, MiB | 502.1 | 499.1 | 416.2 |
| Peak private during cycles, MiB | 661.4 | 662.9 | 582.3 |
| Working set after idle, MiB | 461.5 | 425.8 | 399.3 |
| Private after idle, MiB | 623.6 | 594.0 | 568.7 |
| Longest logged GC pause, ms | 33.2 | 29.3 | 31.0 |
| Frontend CPU across cycles, seconds | 20.4 | 21.7 | 14.5 |
| Median fit, ms | 1301 | 1053 | 1050 |

In both comparisons the first session had the slower fits, regardless of compiler setting.
The heap-only and combined runs were within 4 ms in the repeat. All five sessions passed the
final reference fit to 0.00 dB at the reported precision. The 84 chart fits each produced ten
filters and the 252 edits were checked against the updated model. This covers live chart and
fit work. Larger libraries, sustained manual dragging, a full editor session, multi-hour use and
other hardware remain unmeasured. Recheck those before treating the compiler choice as settled.
To restore normal tiered compilation independently, remove `-XX:TieredStopAtLevel=1` from the
Windows launcher options and rebuild. The heap-only variant models that change.

## Package checks

The local Inno installer (90,642,660 bytes) reused the staged worker. Installation, upgrade,
both 396-file checks, the installed self-tests, refusal while running and removal passed.
The existing app and its data were unchanged. All 314 desktop tests passed with the reduced
icons. Gradle reused Android (396 passes) and shared (546 passes, one skipped benchmark).
89 focused Python tests passed. The full Python suite was not repeated.

## Reproduce locally

From the worktree root, use a Windows Compose distributable, Python 3.10 with psutil and fresh
output filenames. The tool copies the image once per invocation and only rewrites that copy.
The profile mode requires the package test, a disposable test home, a trace and disabled scans.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
$image = "android/desktop/build/compose/binaries/main/app/SquigMatch"
py -3.10 packaging/profile_jvm.py $image start.csv --variants original heap compiler both --rounds 4
py -3.10 packaging/profile_jvm.py $image final.csv --rounds 6
py -3.10 packaging/profile_jvm.py $image soak.csv --variants both original --rounds 1 --cycles 24
py -3.10 packaging/profile_jvm.py $image repeat.csv --variants original heap both --rounds 1 --cycles 12
```
