# EQ editor: presets and shape adjusters (plan, 2026-12-19)

**Built** in 9.2.0-beta.2 (new Windows app, in the source only) and 9.2.0-beta.5 (Android). The released Windows app does not have it. The code is `squigmatch/eq_shapes.py` and `EqShapes.kt` in `android/shared/`.

**The user's idea:** a list of default EQs on the EQ page, plus "shape adjusters". These boost or cut a range (sub-bass, bass, treble, air,
male vocals, female vocals, each one reversible) or apply a generic shape (V, strong V, W, L). Each result can be edited, sent to the device,
or exported.

**Demo:** `.design/overhaul/eq-shapes.html` (git-ignored). Open it with the `design-mockups` server at
http://localhost:8765/overhaul/eq-shapes.html#dark-glass-ocean. It is live: the shapes build real biquad bands, the curve and the faders update
as you pick, and Reverse flips the range shapes.

## Design
- **Location:** a "Presets & shapes" panel in the EQ editor's left column, in the Reference design 2 style. Today's preset, file and export
  buttons stay as they are.
- **Range shapes** (boost by default, cut with Reverse):
  - Sub-bass: low shelf at 50 Hz.
  - Bass: low shelf at 110 Hz.
  - Male vocals: peaks at 220 Hz and 1.4 kHz.
  - Female vocals: peaks at 2.6 kHz and 5 kHz.
  - Treble: high shelf at 4.5 kHz.
  - Air: high shelf at 11 kHz.
- **Overall shapes:**
  - V: low shelf 100 Hz, dip at 1 kHz, high shelf 6 kHz.
  - Strong V: the same, stronger.
  - W: low shelf, dip at 450 Hz, lift at 2.5 kHz, dip at 6 kHz, high shelf.
  - L: low shelf with a gentle treble roll-off.
  - Warm tilt and Bright tilt.
- **Amount:** a slider from 1 to 12 dB, plus Subtle (2), Moderate (4), Strong (7) and Extreme (10).
- **Combining:** shapes stack. Replace starts from flat; Add on top keeps the current EQ and appends the shape bands.
- **Ready-made presets:** named combinations, each with Send to device and Export: Bass head, Vocal focus, Fun V, Detail, Laid back and Club.
- **Shapes are only a starting point.** Every band they make is a normal band, editable on the graph, the knobs, the faders and the table.
- **Band budget:** a line shows how many bands the result uses against the connected device's limit. Shapes respect the device lock: a device
  without shelves gets peak approximations, and frequencies and gains are clamped.

## Build (when it is scheduled)
1. **The shape library as shared data:** `squigmatch/data/eq_shapes.json`, holding names, filter recipes as fractions of the amount, and preset
   combinations. Python (`squigmatch/eq_shapes.py`) and Kotlin both read it, with one golden test that both produce the same filters.
2. **Engine:** a `shape_bands(shapes, amount, reverse, device)` bridge function that applies the device lock. The CLI gains `--shape`.
3. **UI:** the panel in the Compose EQ editor (phase 5), used by both desktop and phone layouts. On phone the panel becomes a sheet.
4. **Tests:**
   - each shape's response at key frequencies, for example bass boost at 6 dB gives about +6 dB at 30 Hz and about 0 at 1 kHz;
   - reverse equals the negated shape;
   - stacking adds the curves together;
   - a device without shelves gets peaks.
