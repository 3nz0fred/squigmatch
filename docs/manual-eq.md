# Manual EQ editor

Edit a parametric EQ by hand, up to **12 bands**, on PC and Android, with the graph updating instantly.
A fitted EQ can be opened in the editor and refined; an edited EQ is used for listening, exports and pushing to
Equalizer APO exactly like a fitted one.

## Model (shared, `squigmatch/manual_eq.py`)
* `Band(type, fc, gain, q, enabled=True)`; type is `PK` (peak), `LSC` (low shelf) or `HSC` (high shelf).
  Limits: fc 20–20 000 Hz, gain −30…+30 dB, Q 0.1–30 (shelves 0.4–1.5 is *recommended*, not enforced).
* `ManualEq(bands, preamp)`: add (at a frequency, defaults PK 0 dB Q 1.0), remove, duplicate, move, set fields
  (clamped), bypass, sort by frequency, flatten (all gains 0), reset. Max 12 bands. A fit with more filters opens with its 12 strongest.
* Curve: `response_db(freqs)` of the enabled bands (dsp.cascade_db); per-band curves for highlighting.
* Clipping: `peak_db()` = highest point of the curve + preamp; `clipping_over_db()` = max(0, peak); `avoid_clipping()`
  sets preamp = −(highest point of the curve), rounded down to 0.1 dB.
* Undo / redo: every change is one step (drags are coalesced by the UI: begin/end), 100 steps.
* Text: `from_text(text)` reads Equalizer APO / AutoEQ ParametricEQ (`Preamp: -5.8 dB`,
  `Filter 1: ON PK Fc 105 Hz Gain 4.1 dB Q 0.70`, LS/LSC/HS/HSC/PK/PEQ, OFF = bypassed, `Filter:` without number);
  `to_apo_text()`, `to_autoeq_text()` (same format, AutoEQ header), Wavelet GraphicEQ via export.py.
* `from_filters(filters, preamp)` / `to_filters()` bridge to the fitted-EQ world (PEQFilter).

## Look (both apps; dark first, follows the app theme)
* **Graph**: log 20 Hz–20 kHz, ±12 dB (grows to ±24 when a band needs it), faint grid, region names along the top.
  The total EQ curve is a thick accent line. Each band is a **numbered circle in its band colour**. Colours
  follow frequency order, not band number: they are sampled along the chosen scheme (Sunrise by default, Spectrum, Ocean, Sunset,
  Aurora, Ember, Orchid, Mono accent, a custom 2–5 swatch gradient, or a saved scheme; the **Colours** dropdown in
  the EQ curve header), then given a lightness ramp so low bands are darker and high bands lighter, and no two bands
  share a colour. Schemes are kept in `band-colours.json`. The **selected band** gets a halo and its own curve drawn and
  shaded in its colour. Bypassed bands are drawn hollow/dim.
* Optional overlays when a source/target pair is loaded: target, source and source + EQ (toggle).
* **Interaction**: drag a node = frequency (x) and gain (y); wheel over a node (PC) / pinch on it (Android) = Q;
  double-click / double-tap empty graph = add a band there; right-click / long-press a node = menu (bypass,
  duplicate, delete, shape). Click a node = select.
* **Band inspector** under the graph: `Band ⓝ ‹ ›`, Shape dropdown, Frequency (− value +, Hz), Gain (− value +, dB),
  Width Q (− value +), Bypass. Typed values are accepted; +/− step: freq ×2^(1/12), gain 0.1 dB, Q 0.05.
* **Band controls** panel with three views:
  * **Knobs**: one card per band — number badge in its colour, Bypass, Shape dropdown, a large Gain knob with its
    value, small Frequency and Q knobs with values. Cards scroll horizontally.
  * **Faders**: vertical gain faders side by side, with frequency below each. Each is drawn in its band colour
    from 0 dB with a large thumb; press anywhere on the column to jump there and drag (Shift = fine, double-click
    = 0 dB; Android: tap or drag anywhere on the strip).
  * **Table**: #, shape, frequency, gain, Q, bypass, delete — all editable inline.
  * Header shows "N bands · M enabled", **+ Add band** and **− Remove band**. Add band puts a flat one-octave peak
    on the lowest free set point, band 1 to band 12: 20, 32, 63, 125, 250, 500 Hz, 1, 2, 4, 8, 12 and 16 kHz (a set
    point is free when no band is within 1/6 octave of it), in its place by frequency. Remove band takes out the
    highest-numbered band, so bands come off last to first. Deleting a particular band from its card still works;
    the next Add band refills that set point.
* **Reset** keeps the number of bands but resets everything: flat peaks spread evenly 20 Hz–20 kHz with a matching
  Q, preamp 0 dB (one undo step). Tools → "Zero all gains (keep frequencies)" is the gentler version.
* **Restore** goes back to the EQ as it was last loaded (a fit, a preset or a device slot). Each band card also has a
  reset button. Undo brings back removed or cleared bands with their settings.
* **Preamp** row: slider (−30…0 dB) + value; a warning "Clipping risk — x.x dB over" when the curve + preamp > 0 dB,
  and an **Avoid clipping** button.
* **Buttons**: Undo, Redo, Restore, Reset, and on PC Load from fit. **Tools** menu: Flatten, Zero all gains, Sort by
  frequency, Clear all bands, Import file…, Paste from clipboard; on PC also Save as preset… and Export / Copy (APO,
  AutoEQ, Wavelet). On Android, Load IEM fit / Load headphone fit are in the Tools menu, and Save as preset, Export and
  Send to DAC are in the top bar.

## Where it lives
* **PC**: the **EQ editor** top tab. **Load from fit** copies the IEM or headphone fit into it.
  Push to Equalizer APO and the A/B player use the editor's EQ while that tab is active.
* **Android**: the **Editor** tab in the bottom bar, or **Edit in editor** on a match result; Save / Share /
  Copy export the edited EQ. The curve maths runs in Kotlin (instant while dragging); import/export text goes
  through the Python bridge so both apps read and write identical files.

The preset library (phase 5) and Device EQ (phase 6) use this editor: presets open in it, and device slots are read
into it and written from it. The 3D knobs, full-width band cards and fast drag updates are from 9.0.0.
