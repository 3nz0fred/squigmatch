# Windows endurance check · 31 December 2026

## Twenty continuous cycles

The [graphics probe](windows-graphics-lifetime.md) ran for 20 minutes 33 seconds of activity
in one window, then idled for 44 seconds. The same context stayed open. The final collection
and cache release were separate diagnostics after the idle sample. The 64 MiB limit was
restored immediately. No diagnostic cleanup ran during the cycles.

Every cycle opened Browse, searched, reset filters, fitted an IEM pair and a headphone pair,
dragged the charts, tested zoom and reset, edited the EQ, and added and cleared ten curves.
The editor exercise included six band drags, wheel and knob changes, add/remove, bypass,
undo/redo, tone and faders. Some actions used the view model directly. Data and model changes
were checked, without a pixel assertion for every control.

| Check | Result |
|---|---:|
| Synthetic mouse events | 59,020 |
| Browse exercises, fits and zoom checks | 40 each |
| Band drags changing the model | 120 of 120 |
| Ten populated comparison series followed by clear | 20 of 20 |
| Out-of-memory errors, logged exceptions and surviving app processes | 0 |

[Comparison checkpoints](windows-endurance-cycles.csv) include the whole-tree peak working
set per cycle, followed by counters sampled during the ten-curve comparison. Each row reflects
one cycle. Process and JVM memory use MiB. Columns from DirectContext onward are Skia object
counts. These are medians within consecutive groups of five comparisons.

| Measure | 1–5 | 6–10 | 11–15 | 16–20 |
|---|---:|---:|---:|---:|
| Frontend working set, MiB | 447.6 | 481.5 | 501.9 | 501.0 |
| Frontend private commitment, MiB | 633.5 | 667.8 | 694.3 | 699.4 |
| Worker working set, MiB | 85.0 | 85.8 | 86.2 | 86.2 |
| JVM commitment, MiB | 196.7 | 215.4 | 217.3 | 218.5 |
| Heap capacity, MiB | 50 | 64 | 64 | 64 |
| Frontend handles | 1052 | 1060 | 1051 | 1050 |
| Frontend threads | 88 | 88 | 87 | 87 |

There was one DirectContext, two surfaces and 85 render nodes at every comparison.
Wrapper counts for transient paths and bitmaps varied substantially with collection timing.
[Phase snapshots](windows-endurance-phases.csv) show that, between the last clear and the
idle reading, paths fell from 66 to 25, bitmaps from 50 to 19, paragraphs from 197 to 95
and paint objects from 593 to 226. An additional collection and temporary cache reset left
those counts unchanged. They matched the short release trial after its collection.

The process tree peaked at 625 MiB working set and 1100 MiB private commitment. The peaks
can occur at different times. After idle, frontend and worker together used about 575 MiB
working set and 818 MiB private. The diagnostic cache reset then reduced frontend private
commitment by another 64.5 MiB, while working set changed by only 1.1 MiB. This agrees with
the short control experiment.

The second half of the working-set series flattened. There was no accumulation of rendering
contexts, surfaces or handles proportional to cycle count. This does not exclude native
retention, especially across repeated window destruction or after hours of use. The probe
itself retained 40,920 event-loop readings and 59,020 input timings until exit. The saved
timing files totalled 2.6 MiB. The exact in-memory overhead is unknown.

## Responsiveness

The 99th percentile for input queue delay was 2.61 ms, with a 19.5 ms maximum. An independent
20 ms timer posted a UI-thread callback whenever the previous one had completed. Its 99th
percentile was 14.77 ms, with 170 delays over 50 ms, 62 over 100 ms and a worst delay of
481 ms during the slider exercise. The longest logged GC pause was 75.8 ms. One GC pause
cannot explain the longest delay. The probe searched UI semantics, collected detailed memory
statistics and shared the machine with Python verification. The readings include this work.
These queue timings do not measure physical input or display latency.

## Checking the long waits

Two [ten-cycle follow-ups](windows-timing-check.csv) used the same app, fresh synthetic homes
and no JVM native tracking or Skia wrapper counters. The probe captured the event thread stack
when a pending callback had waited over 70 ms at a timer tick. Startup and idle stacks were
excluded. In the first run, all 29 sampled stacks were checking whether a test control was
visible. Of those, 27 were inside the Windows screen position query.

The second run changed only the test helper. It matched control labels before requesting
bounds, avoiding a screen position lookup for every unrelated node. All ten cycles again
passed the graph and editing checks. The one captured stack was in Compose during a headphone
tab change. Each run moved all 60 requested EQ bands. Event counts vary because drag sweeps
continue while a fit runs.

| Queue measurement | Original search | Match label first |
|---|---:|---:|
| Synthetic inputs | 30,502 | 30,750 |
| 99th percentile input delay (ms) | 2.30 | 2.30 |
| 99th percentile UI delay (ms) | 12.03 | 6.66 |
| Longest UI wait (ms) | 430.87 | 94.41 |
| Waits over 100 ms | 29 | 0 |

This implicates the test helper in the largest stalls. It does not establish a speedup in
the production UI. Both sessions overlapped parts of Python verification, with different
system load. Use label-first checks in subsequent tests and verify any remaining tab delay
independently before changing application code. No physical input was used.
