# EQ tab: start, shape, tone, fine-tune

**Goal:** someone with a fitted IEM and someone making their own EQ both get going in one or two taps, on Windows and Android, with the same blocks in the same order. Nothing they tap for a shape or a tone can overwrite their own bands.

The old Qt app is left alone.

## Decisions

1. **Order on screen:** Start from, Shape, Tone, Bands, then listen, save and send. No wizard and no pop-up menu for these.
2. **Shape and tone are a layer** on top of the user's own bands. One shape at a time, with Strength 0 to 150 % (100 % when chosen). The layer replaces Apply, Reverse, Add on top and the six ready-made presets.
3. **Start from:** My fit (IEM and headphone separately when both exist; greyed out with a reason when there is none), Saved or online, Import file, Paste, Blank. Each replaces the bands, clears the layer, sets the Restore point, is one undo step, and says "Replaced your EQ" with Undo.
4. **Blank** is five flat bands on both apps.
5. **Avoid clipping** is on for a new EQ. Blank always turns it on; the other starts keep the user's switch. A saved state keeps what it had.
6. **Total boost of the layer is at most +12 dB** (the peak of the layer's own curve). Above that every gain of the layer is scaled down together and the screen says "Boost limited to +12 dB".
7. **Everything leaves as the combined result:** graph, listen, save as preset, copy, export, push, send. The layer's 0 dB filters are never written. The user's own flat or switched-off bands are left out only on the way out, never from the editor; an EQ that is all flat still leaves as it does today.
8. **Band limit:** own bands plus layer must fit the limit in force (12, or the chosen device's). A shape or slider that would go over is disabled with "No free bands: remove one". If a later change (another device, a new own band) makes it too long, nothing is dropped silently: say how many bands are over. Only Save as preset is blocked, above 12 bands. A device write is never blocked: the engine re-fits to what the device takes and shows the result first. Text export and Push to APO are never blocked. Only the user's own switched-on bands with a gain count.
9. **Undo** covers the layer; one slider drag is one step. **Restore** goes to the last Start from result, leaves the Avoid clipping switch as the user has it, and is off once restored. A shape never moves that point, on either app.
10. **Turn into bands** copies the layer into ordinary bands (one undo step) and clears it.
11. **Old saved states** load with an empty layer. A newer state read by an older version must still load its own bands.
12. **Listen** compares at the same loudness by default, so quieter does not sound worse. The preamp moves smoothly while playing.
13. Devices without shelf filters keep the existing peak stand-ins, and the screen says the shape is approximate.

## Tone sliders (0 in the middle)

| Id | Label | Range dB | Filters at value t |
|---|---|---|---|
| tilt | Tilt | -4..4 | LSC 125 Q 0.40 gain -t; HSC 6300 Q 0.40 gain +t |
| bass | Bass | -8..8 | LSC 105 Q 0.70 gain t |
| warmth | Warmth | -4..4 | PK 250 Q 0.70 gain t |
| voices | Voices | -4..4 | PK 2750 Q 1.00 gain t |
| treble | Treble | -6..6 | HSC 4500 Q 0.70 gain t |
| low_volume | Low volume | 0..8 | LSC 100 Q 0.70 gain t; HSC 10000 Q 0.70 gain 0.4 t |

## Shapes at 100 %

| Id | Label | Filters (type Hz dB Q) | Line under it |
|---|---|---|---|
| flat | Flat | none | No change |
| bass_lift | Bass lift | LSC 105 +5 0.70 | More bass |
| deep_bass | Deep bass | LSC 50 +5 0.707 | Lifts only the lowest notes |
| less_boom | Less boom | PK 150 -3 1.0 | Trims the upper bass |
| warm | Warm | LSC 200 +2.8 0.5; HSC 3000 -2.6 0.5 | Fuller low end, softer top |
| bright | Bright | LSC 200 -2.6 0.5; HSC 3000 +2.8 0.5 | Leaner low end, more top |
| clear_voices | Clear voices | PK 1400 +2 1.0; PK 2750 +3 1.2 | Voices come forward |
| softer_mids | Softer upper mids | PK 3000 -3 1.5 | Takes the edge off voices and guitars |
| softer_s | Softer S sounds | PK 7000 -4 3.0 | Softens "s" and "t" sounds |
| more_air | More air | HSC 11000 +4 0.707 | Lifts the very top |
| v | V | LSC 100 +4.5 0.707; PK 1000 -2.75 0.85; HSC 6000 +4.25 0.707 | More bass and treble, less middle |
| big_v | Big V | LSC 105 +6.25 0.707; PK 1000 -4 0.8; HSC 5500 +5.75 0.707 | A stronger V |
| w | W | LSC 95 +3.4 0.707; PK 450 -2.2 1.2; PK 2500 +2.8 1.3; PK 6000 -1.8 1.8; HSC 11000 +3.2 0.707 | Lifts bass, upper mids and top |
| l | L | LSC 110 +4 0.707; HSC 5000 -2 0.707 | More bass, gentler treble |

These are starting values, calculated but not yet judged by ear.

## Tasks

- [x] 1. **Shared core** (shared Kotlin and Python): shape data, layer model, limits, saving, undo, tests. No screens.
- [x] 2. **Windows:** view model, wide and narrow screens, every output uses the combined result.
- [x] 3. **Android:** the same blocks on the shared core; empty editor offers Import and Paste.
- [x] 4. **Graph:** thick line is the result, thin line is the user's own bands; dragging edits own bands only. Same on both.
- [x] 5. **Import Wavelet (GraphicEQ) text** by fitting it to bands, with the fit error shown.
- [x] 6. Review by a second model, pictures at 1366x768, 1920x1080 and phone size, changelog and README.
