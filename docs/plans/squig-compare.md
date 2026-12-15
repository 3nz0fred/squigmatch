# Plan: squig-style comparisons (Windows + Android)

Status: **built** (C1-C6 shipped in 9.1.0-beta.1). Follow-up built after that: **references** (separate dashed target list, cap 4),
**tilt** (squig's preference adjustments) and the **rig converter** with its acknowledgement: engine, Windows and Android
(see CHANGELOG `[Unreleased]`, android/ENGINE_API.md "References, tilt and the rig converter"). Written 2026-12-05.

## 1. What "squig-style" means

The comparison view on squig.link sites is CrinGraph
(github.com/mlochbaum/CrinGraph, `graphtool.js`). Its main features:

| Feature | How CrinGraph does it |
|---|---|
| Many curves on one graph | Click picks one curve; ctrl/middle-click adds more. A manager lists each active curve with its colour, hide, **pin** (survives new picks), remove and a per-curve dB offset. Variants switch from a dropdown. There is no hard limit. |
| Targets | Chosen the same way as headphones, and listed separately. |
| Normalisation | Either "dB" mode (match loudness to a pink-noise phon level, ISO 226 weighting), which is the default, or "Hz" mode (curve = 60 dB at a chosen frequency). |
| Baseline | Click a curve's baseline button and every curve is shown *relative to it*. Click again to turn it off. |
| Channels | L, R or average. The average is taken in **linear amplitude**: `20·log10(mean(10^(dB/20)))`. A red "!" flags L/R imbalance. |
| Smoothing | A smoothing spline, level 0–10 (default 5). It smooths bass more than treble. |
| View | y-scale slider, bass/mid/treble zoom, and a hover readout of every curve. |
| Share / export | A `?share=Name_1,Name_2` URL and a PNG screenshot. Forks add a CSV of active curves. |

## 2. What SquigMatch already has (verified in code)

- **One index over every squig site, with search:** `squig.build_index`, `search_index` (squig.py:415), and `same_model_entries` (:449), which finds one model across sites on the same rig.
- **Measurement download and cache:** `download_measurement` (squig.py:495). It **averages L/R and seatings in dB straight away** (`np.mean`, squig.py:508), so the separate channels are thrown away.
- **Curve maths:**
  - 500-point grid (`dsp.FREQ_GRID`);
  - `smooth_octave` (dsp.py:147);
  - `band_mean` (dsp.py:166) and `level_at` (dsp.py:173), used for normalising;
  - stacking/median `measurements.summarize` (measurements.py:67);
  - rig conversion `rigs.compensation_db` (rigs.py:63);
  - target curves `target_curves.py`.
- **Charts:**
  - Windows `ui/graph.py:ResponseGraph` (pyqtgraph, hover readout at `_on_mouse` :562, colours dialog).
  - Android `chart/ResponseChart.kt`, `ChartLegend.kt` and `ChartColorStore.kt`.
  - **Both charts are built for a fixed set of six series** (source, target, raw target, result, EQ, error, plus the spread band). Examples: `set_data` graph.py:471, `ChartData.kt`, and bridge `_curves` bridge.py:415.
- **Lists:** library favourites and owned lists (`library.py`), and per-side stacks.

So the data side is mostly there. The missing piece is a **list-of-N-curves model** and a chart that draws it.

## 3. Proposed feature: "Compare"

A new top-level destination on both platforms:

- Windows: a **Compare** tab next to Workspace, EQ editor and Device EQ.
- Android: a fifth **Compare** item in the new bottom bar.

### 3.1 What the user does

1. Search (the same search box and library browser as Match) and tap results to **add** them. Each one appears in a curve list with:
   - a colour swatch;
   - the reviewer and rig;
   - a variant dropdown;
   - an eye (hide);
   - a pin;
   - a ± dB offset;
   - × (remove).
2. **Add target…** opens the existing target-curve picker, and targets join the same list, drawn dashed.
3. Toolbar:
   - **Normalise**: *Loudness (300–3000 Hz)* · *At frequency [500 Hz]* · *Phon (squig)*.
   - **Baseline**: none, or any curve in the list (that curve becomes the 0 dB line).
   - **Smoothing**: off, 1/24, 1/12, 1/6 or 1/3 octave.
   - **Channels**: Avg, L or R.
   - Zoom presets.
4. **Hover** shows every visible curve's value at the cursor. With a baseline on, it shows each curve's difference from the baseline.
5. **Hand-offs** (this is where it beats squig.link). From any curve's menu:
   - **Use as source** / **Use as target**, which fills Match and jumps there (Android) or switches tab (Windows).
   - **Match this to that**: pick two curves, and it fills both sides and runs the fit.
   - **Stack these** puts the selected same-model curves into one side's stack.
6. **Save set** keeps named comparison sets (stored like presets). **Share** has two parts:
   - a squig-compatible text link when every curve is on one site, built as `<site>/?share=A,B`;
   - otherwise a SquigMatch code that round-trips the full set (model, variant, site, offset, pin).
   - **Export**: PNG of the graph, plus a CSV of the visible curves at 1/48 octave.

### 3.2 Engine (shared Python, one module)

New file `squigmatch/compare.py` holds pure functions, and both apps use it:

```
CurveRef      = {id, kind: measurement|target|local, entry/variant or target id, colour, offset_db, hidden, pinned}
CompareSet    = {curves: [CurveRef], norm: {mode, hz, phon}, baseline_id, smoothing_oct, channel}
render(set, loaded) -> {freqs, series: [{id, label, db[], colour, dashed, imbalance}], y_range}
normalise(db, mode, ...)   # band_mean / level_at / phon (new, ISO 226)
apply_baseline(series, baseline_id)
channel_view(L, R, which)  # "avg" = linear-amplitude mean (CrinGraph rule)
imbalance(L, R)            # worst-region |L-R|, weighted to fall off ~10 kHz (CrinGraph: Kadane over weighted diff)
encode_share(set) / decode_share(text)
to_csv(render_result)
```

- **Channels**: `Measurement` gains an optional `channels_db` (list of arrays). `download_measurement` fills it in, and **`spl` stays exactly as today**, so fitting results do not change. Only Compare reads `channels_db`.
- **Bridge** (`squigmatch_mobile/bridge.py`):
  - `cmp_get()`, `cmp_add(kind, entry_key, variant)`, `cmp_set(patch_json)`, `cmp_remove(id)`, `cmp_render(points=256)`;
  - `cmp_share()`, `cmp_import_share(text)`, `cmp_csv()`;
  - `cmp_to_match(id, side)`.
  - It returns a generic `series[]` payload instead of the six fixed keys.
- **Golden tests:**
  - linear-amplitude average against hand-computed values;
  - 60 dB-at-Hz and band-mean normalisation;
  - baseline subtraction (the baseline itself becomes 0);
  - imbalance on synthetic L/R with a known bump;
  - share encode/decode round-trip, including names with spaces and underscores (a known squig weakness);
  - CSV header and row count.

### 3.3 Charts

- **Windows:** add a `CompareGraph` (a new class reusing `ResponseGraph`'s axes, log-x, `nice_range`, colour dialog and hover code) that draws `series[]`. `ResponseGraph` itself stays unchanged, so Match has zero risk.
- **Android:** add `ChartSeries(id, label, db, color, dashed)` and a `drawSeries` path in `ResponseChart.kt` beside the fixed `ChartData` path. Legend chips are generated from the list, and colours are auto-assigned from a fixed palette that stays distinct in both light and dark themes. Long-press a chip for pin, offset, baseline and remove.

## 4. Build phases (each one ships on its own)

| Phase | Contents | Rough size | Exit check |
|---|---|---|---|
| **C1 Engine** | `compare.py`, `channels_db`, bridge `cmp_*`, golden tests | 1 agent | pytest green; golden vectors match CrinGraph formulas |
| **C2 Windows view** | Compare tab, curve list, toolbar (normalise, baseline, smoothing), hover, hand-offs to Workspace | 1 agent | pytest-qt tests; manual check against a squig.link page for the same two IEMs (curves line up after the same normalisation) |
| **C3 Android view** | Compare destination, `ChartSeries` drawing, list, sheet controls, hand-offs to Match | 1 agent | JUnit + debug build; screenshot review |
| **C4 Channels & imbalance** | L/R/Avg switch, "!" marker | small | golden tests |
| **C5 Save / share / export** | saved sets, share codes, squig link, PNG/CSV | 1 agent | round-trip tests |
| **C6 Phon normalisation** | ISO 226 loudness mode (squig default) | small, maths-heavy | compare offsets with CrinGraph's `find_offset` on fixed curves |

Same working method as this release: sonnet agents build in worktrees, I review diffs with evidence, then one release per phase or two.

## 5. Decisions for you

1. **Default normalisation.** I recommend our existing 300–3000 Hz loudness mean, since it matches how Match aligns curves. Phon (squig's default) comes in C6 as an option.
2. **Curve limit.** I recommend a soft cap of 10 on Android (legibility and memory) and none on Windows.
3. **Cross-rig curves (711 vs 5128) on one graph.** I recommend allowing them with a rig badge and a warning, and converting only when a compensation curve is installed (the same rule as Match).
4. **Where Compare lives on Android.** I recommend a fifth bottom-bar item. The alternative is a mode inside Match.
5. **Share links.** I recommend squig-compatible links when possible, plus our own code otherwise. Nothing goes to a server: the link is the data.

## 6. Risks

- Some sites store only an averaged file, so L/R is shown only where both files exist. The channel switch is disabled with a tooltip otherwise.
- Comparing many curves on Android downloads several files. They use the existing 30-day cache and are loaded lazily, with a spinner per row.
- Squig share names are not unique across sites. Our code carries the site as well, so it round-trips exactly. A squig link is only offered for single-site sets.
