# Theme gallery, live theme engine and Windows polish (design)

Approved by the user on 2026-12-13: concept B (a theme gallery), shown as an interactive mockup with Flat/Glass,
Dark/Black/Light, themes ordered subtle → colourful, and a "hint" of depth — "bang on, lets go with that".

## Why

After 9.1.0-beta.9 the Windows app uses Android's colours but still feels unfinished:

- Corners are mixed: square boxes, smooth pills and artefacts at corners.
- Padding and alignment are off in places, worst in the library / Level match / 711↔5128 row.
- The top page selector is off-centre and boxed in Glass.
- Choosing a look is spread over three places (Settings Theme row, Style row, a Themes… dialog), each of which needs a restart.
- The theme editor is raw: hex boxes, unlabelled sliders, empty gaps.

The user wants the look to be simple to choose, always readable, live, and polished, with a tiny hint of
skeuomorphism.

## Goals

1. **One Appearance gallery** replaces the Theme row, Style row and Themes… dialog:
   - Two switches: **Material** (Flat / Glass) and **Mode** (Dark / Black / Light).
   - Below them, a row of **theme cards ordered subtle → colourful**, each a small live thumbnail drawn in the chosen material and mode, with a colourfulness mark (1–4 dots).
   - The last card is **Make your own**.
2. **Live.** Any choice changes the whole running app at once, with no restart and no lost state. Windows, dialogs, graphs, painted controls and Glass all follow. A window switched live looks exactly like one started in that look.
3. **Readable everywhere.** Every offered combination (theme × material × mode) passes the contrast rules on every surface: text 4.5:1, identifying marks 3:1, including text over the Glass wash, strips, pills, inputs and fills. A theme that can't pass isn't offered.
4. **Subtle → colourful.** Each theme carries a colourfulness level 0–3. It orders the gallery and caps how strong the Glass colour wash may be:
   - subtle themes get a faint wash
   - colourful themes get a stronger one, always within the readability rule
5. **A hint of depth (skeuomorphism)**, as in the mockup's "A hint":
   - cards: a soft shadow and a faint top edge-light
   - the main (filled) button: a gentle top sheen
   - inputs: look slightly sunk in (a darker top edge)
   - switch thumbs: a small shadow
   - the metal knobs stay as they are

   The depth is the same in Flat and Glass and costs nothing while dragging.
6. **Polish pass.**
   - The top tab bar is centred in the window as one pill row, with no box around it in Glass.
   - The library / Re-index / Level match / Hz / 711↔5128 controls sit in one proper bar with equal control heights, aligned baselines and nothing clipped.
   - The Source and Target cards line up: titles, rows and Load rows at the same heights.
   - The stray empty dropdown beside Source search is gone or given its job.
   - The ☆ / Mine buttons match the button system.
   - Glass strips have the same rounded corners as what they hold.
   - Every remaining square or mismatched corner follows the tokens.
7. **"Current" is renamed "Flat"** everywhere it is shown.

## Non-goals

- No new colour maths: `themes.generate_roles` and Android's `Tonal.roles` stay identical, and colourfulness does not change roles.
- No layout redesign beyond the polish list.
- No new settings apart from what the gallery replaces.

## Anti-goals (a failure even if it works)

- Any combination the gallery offers has unreadable text anywhere.
- Switching live leaves any part of the app in the old colours, or loses the user's loaded curves, EQ or tab.
- Saved settings or saved custom themes from 9.1.0-beta.9 stop loading.
- Dragging a ball, knob or slider gets slower.
- Windows and Android drift apart in the shared theme data.

## The themes (shared data, `squigmatch/data/themes.json`)

Ids stay the same, so saved settings keep working. Each preset gains `"colourfulness": 0..3`, and the gallery
shows them in this order:

| id | shown as | colourfulness |
|---|---|---|
| mono | Graphite | 0 |
| high-contrast | High contrast | 0 |
| default | Slate | 1 |
| ocean | Ocean | 1 |
| forest | Forest | 2 |
| sunset | Sunset | 3 |
| colourful | Colourful | 3 |

**Glass wash cap.** The Glass backdrop peak alpha becomes `min(the contrast-safe peak, cap[colourfulness])`, with
`cap = [0.20, 0.32, 0.44, 0.55]` stored in `styles.json`. Windows and Android both apply it. The shared Glass
vectors gain the cap, and the Kotlin test must reproduce it.

**Custom themes.** They default to colourfulness 1, or 3 when their variant is "colourful".

## Make your own (guided, on rails)

A small panel, opened from the last card:

- **Colour:** a wheel of curated seeds, 16–24 hues at safe saturation.
- **Feel:** Subtle ↔ Colourful in 4 steps, which sets the variant (standard / colourful) and the colourfulness level.
- **Name.**
- **Live preview:** the whole app.

There are no raw hex boxes. Existing custom themes keep every field they have, still load, and appear as
cards. A custom theme is saved only if it passes the same readability check as the presets.

## Live theme engine (Windows)

- **One entry point:** `style.apply_look(app, material, mode, theme_id)`. It updates the palette globals, the style sheet, the Glass install state and the window title bars, then emits `style.look_changed`.
- **Restyle hooks.** Every widget that fixes a colour when it is built (about 15 inline style sheets and 33 pyqtgraph pens and brushes at the time of writing) restyles on `look_changed`. Painted widgets just repaint.
- **Glass on and off live:**
  - install or remove the backdrop filter
  - set plot backgrounds
  - turn strips and pills on or off
- **Settings** saves the choice; nothing asks to restart.
- **Test that pins it:** build the main window in look X, switch it live to look Y, and grab it. That image must equal a window built fresh in Y, pixel for pixel, for a set of looks covering both materials and all three modes.

## Android (parity)

Android already switches live. It gets:

- the shared theme data: names, order, colourfulness and the wash cap
- "Current" shown as "Flat"
- colour-theme chips shown as small thumbnail cards in gallery order with the colourfulness mark
- the same depth hint where Compose allows: card shadow elevation, a sunk look on fields, and a sheen on the filled button

Android app code changes only for these.

## Calls made after the builder check (lead's calls)

1. **Names.** "Graphite" and "Slate" are real renames of the shown `name` in `themes.json`. The user approved them in the mockup. Ids, vector keys and saved settings are unchanged. Android shows the same names, because it reads the same file.
2. **Failing combinations.** These are fixed automatically, as today:
   - the wash search lowers the peak
   - panel, strip and pill alphas rise up to their caps

   A card is hidden only for a material and mode where text still can't reach the rule after that. A test asserts that no preset is ever hidden.
3. **Flat.** Colourfulness does not change Flat. In Flat, subtle → colourful comes from each theme's own roles: the colourful variant already tints surfaces. The dots and the order are the same in both materials.
4. **The cap.** The peak search starts at `min(backdrop.stops[0], cap[colourfulness])` and keeps the 0.10 floor.
   - The panel, strip and pill alphas are worked out from the capped peak.
   - `glass_vectors.json` is regenerated, with each entry's colourfulness, and Kotlin must reproduce it.
   - High contrast at cap 0.20 is intended: its point is contrast.
5. **Custom themes.**
   - The four Feel steps map to: 0 = standard with colourfulness 0; 1 = standard, 1; 2 = standard, 2; 3 = colourful, 3.
   - Mono stays a preset (Graphite) only.
   - Opening an older custom theme keeps every field it has: hex seed, secondary, tertiary, contrast, true black. Those fields stay until the user picks a new colour on the wheel. The panel says "Custom colour kept" while that's true.
   - A custom theme that can't pass in some combination is hidden there, as in 2.
6. **Live-switch test.**
   - It compares `grab()` images, so the OS title bar is excluded and checked separately: the title bar colour is set.
   - Tolerance: each channel within 2, on at least 99.9% of pixels. This allows for pyqtgraph antialiasing.
   - No hover or animation state.
   - A second test checks that an open Settings dialog and an open graph window restyle too.
7. **Tab bar.** The "top tab bar" and the "page selector" are the same control: the root QTabWidget's tab bar.
   - The empty dropdown beside Source search is the existing per-side combo. Keep its job.
   - Give it the same frame as the inputs, and hide it while it has no items.
8. **Android thumbnails** render in the chosen material and mode, as small composables. The Kotlin tests run locally and uncached, with `--no-build-cache`; CI does not run them yet.

## Calls left to the builder

Exact pixel values for shadows and sheen, provided they match the mockup's "A hint". How restyle hooks are
wired (signal, registry or a mixin). The size and number of gallery thumbnails.
