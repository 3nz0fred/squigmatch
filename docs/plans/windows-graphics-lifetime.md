# Windows native allocations and graphics lifetime · 31 December 2026

The local preview through `70cd65e` uses a 64 MiB Skia resource cache limit. Keep that setting
and the normal JVM cleanup behaviour. No production cache reset or forced collection was added.

## How the probe worked

The tests used a copy of the packaged application with a separate diagnostic launcher built
against the desktop test classpath. The production installer contains no probe. Each run had
its own temporary home, offline synthetic curves, updates off and device scanning disabled.
The probe checked the renderer (Direct3D) and read the cache limit back from the window's
Skia context. No device discovery, device writes or audio playback were part of the exercise.

Three measurements cover different parts of memory.

- Windows process counters provide working set, private commitment, process handles and
  threads. The frontend and the Python worker are reported separately.
- HotSpot Native Memory Tracking ran in detail mode. A JDK 17 baseline at startup and
  `VM.native_memory detail.diff` at idle help separate heap capacity, generated code,
  class metadata, symbols, thread and GC allocations. Tracking has its own overhead.
- Skiko's `skiko.collect.stat` counters track allocations less deallocations of managed
  Skia wrappers by class. They do not report native object sizes or the driver's GPU use.
  Counts may include objects awaiting cleanup. Counts and memory were sampled separately
  near each named phase. Startup samples are especially sensitive to timing.

## Idle control

After one cycle the app idled for 44 seconds. The test requested one JVM collection and waited
five seconds before reading the counters again. The test then temporarily lowered the resource
cache limit to zero on the window thread, checked it and restored the original limit immediately.
The control followed the same schedule with no cache change. The final sample was taken about
five seconds later. Both were separate launches. This tests the effect of the limit on an idle
chart, without destroying the rendering context.

[Phase snapshots](windows-native-control.csv) use MiB for memory columns. The last stage
`released` is the corresponding unchanged-cache reading for the control. Columns from
`DirectContext` onwards are object counts.

| Frontend measure, MiB | Before reset | After reset | Before control wait | After control wait |
|---|---:|---:|---:|---:|
| Private commitment | 607.04 | 542.03 | 607.60 | 606.93 |
| Working set | 414.98 | 414.43 | 415.54 | 415.12 |
| JVM commitment | 182.69 | 182.04 | 181.93 | 181.35 |

The reset coincided with about 64.3 MiB more private commitment released than in the
control. The difference in working set changes was about 0.1 MiB. The readings support a
cache-related commitment, without demonstrating a comparable saving in resident memory.
The JVM-only collection reduced the test's bitmap count from 39 to 19 and the path count
from 45 to 25, with no meaningful change in private commitment. The subsequent cache reset
did not reduce either object count again.

In the reset trial JVM commitment grew about 40 MiB between startup and idle. Of that,
generated code accounted for about 16 MiB, metaspace 10 MiB, heap capacity 8 MiB and symbols
3 MiB. The same phases showed a much larger change in frontend private commitment.
HotSpot cannot assign the remainder to individual native libraries. Subtracting JVM totals
from Windows private bytes cannot measure a graphics leak or GPU residency.

The cache is useful on the next frame. Automatically clearing it after every interaction
would introduce work to repopulate it. Test a memory-pressure or long-minimisation policy
only if commitment is itself a problem, and include redraw time and visible recovery in
that experiment. Keep the normal 64 MiB limit for now.
