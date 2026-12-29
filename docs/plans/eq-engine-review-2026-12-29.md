# EQ engine review · 29 December 2026

**Decision** Keep the Windows one-thread default and seven mathematical changes on the local performance branch. Use `b653199` as the reference for preview work. The review found one reproducible cache invalidation issue, now covered by a regression test. No remaining blocker was found in the reviewed fitting paths. The [handoff](handoff-2026-12-29.md) records what still needs platform and product validation.

## Findings

1. **Resolved, low current exposure** — In `fdf6021`, `_Problem` could retain a caller-owned int32 array while caching whether every filter was a peak. Changing the second element of a two-peak input to a low shelf left the shortcut inconsistent with the visible codes. The response differed by up to 2.99938 dB from a freshly constructed problem in a synthetic reproduction. Current fit paths construct their own code lists and did not show this failure. In `b653199` the problem owns a read-only copy. The regression test mutates the caller's array, checks the original response and verifies internal writes fail. Rebuild a problem to change filter types.
2. **Validation gap, Android** — Shared DSP changed. The Windows checks use NumPy 2.2.6 and SciPy 1.15.3. The Android build pins 1.23.3 and 1.8.1. Repeat the same cases on a supported phone, including 10 and 11 active bands, mixed and frozen filters, and cancellation. Check latency, peak memory and sustained fitting before choosing a mobile batching threshold. The Windows environment change is scoped to the two Windows entry points.
3. **Measurement scope** — The three-way benchmark stops at `9b8c058`. Do not add the peaks-only saving to it. The final replay verifies numerical output only. The desktop startup and memory comparison used the earlier beta. Repeat whole-app tests with equal UI scale, warmed data and matching engines before making a product footprint claim.

## Commit review

Reviewed the eight changes together against `5f4e89a` and checked how later commits replaced earlier paths. The percentages below are reductions in elapsed time from the respective local experiments. Inputs and timing conditions vary.

| Commit | Review focus and result | Evidence |
|---|---|---|
| `b542f54` | Qt and sidecar use setdefault before importing numerical code. Existing overrides survive. No process-wide OS setting or change to the UI worker pool. | 11.96% in the direct original auto versus original one-thread run |
| `93da978` | Single peak bypasses two unused shelves. Mixed banks and promotion keep the general path. | 15.8% in its paired round |
| `fd13d02` | Interleaved float64 view of the complex frequency basis preserves component order. The final forward helper supersedes the original private polynomial helper. | 11.3% |
| `77bdc77` | The three complex-step perturbations preserve the step and parameter order. Regression checks compare separate coefficient calls. | 19.4% |
| `73d4522` | Inclusive frequency slices, an empty cap and column-major reduction order were checked. The direct slicing variant that changed rounding was rejected. | 7.0% balanced, 5.4% including extra headphone pairs |
| `af52faf` | Up to ten **active** bands share a three-parameter pass. Larger banks reuse buffers. They are local to each evaluation. This costs up to about 250 KB extra at ten in isolated testing and saves about 2 MB at 100. | 9.3% |
| `9b8c058` | Numerator and denominator share a basis. Each power retains its own floor of 1e-300 before logging. Work arrays are reused after the forward response has been consumed. | 3.05% overall, 50-band timing inconclusive |
| `fdf6021` | Compress only all-peak active codes. Frozen shelves remain part of the base response. Verify mixed banks and type promotion. See the subsequent ownership fix above. | 9.03% peaks only, 0.48% mixed controls |

## Direct Windows benchmark

Two passes of eight cached jobs with alternating order. Each run used a fresh Python worker. Wall and CPU seconds are mean totals per eight jobs. Memory figures are maximum sampled MiB across both passes. The working set includes resident shared pages. Private commit may be backed by the page file. Sampling every 20 ms can miss short peaks.

| Source | OpenBLAS | Wall s | Process CPU s | Peak working set | Peak private commit |
|---|---:|---:|---:|---:|---:|
| `5f4e89a` | Auto, 24 | 51.064 | 51.242 | 146.44 | 1673.51 |
| `5f4e89a` | 1 | 44.956 | 44.328 | 145.97 | 195.90 |
| `9b8c058` | 1 | 21.288 | 20.930 | 141.16 | 191.80 |

Measured speedups were **2.40× over auto** and **2.11× over one thread**. The 88.54% drop in private commit is distinct from the 3.61% drop in resident memory. This benchmark excludes GUI startup, plotting and hardware access. A 50-band request slightly outscored 100 on one pair (0.422297 versus 0.423327 dB weighted RMSE). Every engine agreed. Do not assume more requested bands always improve a fit.

## Final checks

The eight jobs cover AFUL Cantor to MagicOne (5), the reverse with shelves disabled (8), HiFiMAN Edition XS to Arya Organic (15), and 7Hz Zero:3 to Zero 2 (10, 20, 30, 50, 100). The replay on each side of the ownership fix matched each of six saved records per job. Raw parameter bytes matched, as did the complete result hashes covering types, filters, preamp, weights, errors, offset, history, evaluations and all 500 response points. Maximum change was 0 dB.

All 154 targeted tests passed. The broader Windows run had 2,106 passes, 102 skips and 14 failures. Thirteen passed on isolated reruns with the expected temporary profile or outside the sandbox. The remaining Qt early-close watchdog failure also reproduced on the original beta. See the roadmap for the exact test. Targeted tests cover the Windows thread default, DSP, gradients, complete fitting, manual EQ and hardware planning. The packaged checks cover Qt offscreen startup and the Compose worker's ten-band peaks-only fit. Android, the installer, physical devices and live listening have separate gates.

The final profile at `9b8c058` put scoring at 77–80% of elapsed fit time. The targeted peaks-only change followed that profile. No new changes to solver tolerances, resolution, search or precision are proposed. Preserve the test fixtures and return to [Windows preview work](roadmap.md).
