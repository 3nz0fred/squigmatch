# Windows look: one colour system, shared shapes and type (design)

Approved by the user on 2026-12-12 ("Yes, go ahead") as a roadmap of five phases. This document writes it down
for the builders.

## Why

On Windows the app looks rough next to Android: colours, shapes and type feel disjointed. Android builds every colour
from one Material tonal palette, uses colour layers to show importance (a filled main action, tinted buttons, a
tinted selected tab, tinted info cards) and has one set of shapes and text sizes. Windows uses fixed iOS colours
(blue #0A84FF, green switches, teal/orange/pink/purple accents) that come from no common source, only grey fills
plus one blue, and mixed corner sizes (6, 8, 18 px) and text sizes. A colour theme on Windows changes about 14
colours; switches, warnings and curve colours stay iOS colours.

Goal: Windows looks like the same product as Android, in Current and in Glass, on every built-in and custom theme.

## Goals

1. **One colour system.** Every Windows colour comes from the Material roles Android uses
   (primary/secondary/tertiary/error with their containers and on-colours, surface and its containers, outline).
2. **The same defaults as Android.** The Windows built-in Dark and Light are Android's built-in `Dark` and `Light`
   schemes (`android/app/src/main/java/app/squigmatch/android/ui/Theme.kt`), value for value; Black is Android's
   blackened Dark. Graph line colours are Android's `ChartColors` light and dark sets
   (`android/.../chart/ChartColors.kt`), still overridable by the user's graph colours.
3. **Colour hierarchy.** Main action filled with primary; ordinary buttons tonal (secondary container);
   low-emphasis buttons outlined or text; the selected tab and segment on the secondary container; hint and info
   cards on the tertiary container; warnings on tertiary, errors on error.
4. **One set of shapes and text sizes,** close to Android's proportions, sized for a desktop.
5. **Controls** (tab bar, segmented choices, switches, checkboxes, sliders, knobs, EQ balls) take the new colours
   and shapes.

## Non-goals

- No layout restructuring: tabs, panels and their contents stay where they are.
- Android does not change, apart from the separate Phase 0 bug fix.
- No new features or settings.
- The Glass contract (`squigmatch/data/styles.json`, the contrast rules) does not change. Its colour inputs do, so
  `tests/data/glass_vectors.json` is regenerated and Android must still reproduce it.

## Anti-goals (a failure even if it "works")

- Any text or icon below 4.5:1 on what it sits on (3:1 for large headings and non-text marks such as switch tracks),
  in any built-in or preset theme, light or dark.
- Saved custom themes or graph colours stop working or change meaning.
- Any behaviour change: only paint and style sheets change.
- Colours chosen per widget by hand again, i.e. a hex literal in a widget instead of a role.

## Phases

**0. Android Editor fix** (separate, small). The band row in `EqEditorScreen.BandControls` holds the count plus three
buttons in one Row; on a phone it overflows and text wraps one letter per line. The count gets its own line and the
buttons a FlowRow.

**1. One colour system.**
- `style.py` palette keys stay the names the code reads, but every built-in value comes from roles. New keys for
  the roles that have no name yet: `PRIMARY_CONTAINER`, `ON_PRIMARY_CONTAINER`, `SECONDARY_CONTAINER`,
  `ON_SECONDARY_CONTAINER`, `TERTIARY`, `TERTIARY_CONTAINER`, `ON_TERTIARY_CONTAINER`, `ERROR`, `ERROR_CONTAINER`,
  `ON_ERROR_CONTAINER`, `OUTLINE`.
- Mapping (the same for built-ins and generated themes, in one function used by both):
  BG = surface; CARD = surfaceContainerLow; FILL = surfaceContainerHigh; FILL_HOVER = surfaceContainerHighest;
  CARD_BORDER and SEPARATOR = outlineVariant; TEXT = onSurface; TEXT_2 = onSurfaceVariant; TEXT_3 = outline;
  ACCENT = primary; ON_ACCENT = onPrimary; SEGMENT_ON = secondaryContainer; SEGMENT_ON_TEXT = onSecondaryContainer;
  GLASS_PRIMARY/SECONDARY/TERTIARY = primary/secondary/tertiary.
- The iOS semantic keys stop being colours of their own. Every use of GREEN, ORANGE, YELLOW, RED, PINK, PURPLE,
  TEAL and INDIGO is moved to a role by what it means there: "on" states (switches, the Mine toggle) to primary;
  warnings to tertiary; errors and danger to error; decorative accents to primary, secondary or tertiary. The
  builder lists every use and its new role in the task report. The old keys may stay as aliases of the roles
  during the move, but no widget may read them afterwards.
- Curve colours SOURCE/TARGET/POST/EQ/ERROR = Android's ChartColors for the family (light or dark), unless the user
  set graph colours.
- Built-in Black = Dark with surfaces darkened as Android's `blackened()` does.

**Checkpoint:** screenshots of every tab, Windows next to Android, Dark and Light, Current and Glass, to the user
before Phases 2 and 3. Their call on how it looks.

**2. Shapes and text sizes.** One set of tokens in `style.py`, used by every style sheet and painter:
- Corners: panels 20 px, menus and popups 12, inputs 12, chips and small fills 8, buttons fully rounded (pill).
  Glass panels keep `radius_px` from styles.json.
- Text: one family (`FONT`, Segoe UI Variable, falling back to Segoe UI), including graph labels and ticks. Sizes:
  heading 22/600, title 16/600, body 13/400, label 12/500, caption 11/400.

**3. Control polish.** Tab bar: the selected tab is a secondary-container pill (Android's navigation indicator).
Segmented choices: secondary container with a tick on the selected one. Switch: Material shape: on = primary track
with an onPrimary thumb; off = surfaceContainerHighest track with an outline border and an outline thumb. Checkbox:
primary when checked. Slider: primary active track, secondary-container inactive track, primary thumb. Knobs and the
preamp: primary arc. EQ balls keep the band colour schemes. Glass painters read the same roles.

**4. Check and ship.** Screenshots as at the checkpoint; the Current pixel references (`tests/data/glass_current/`)
and QSS goldens are regenerated on purpose; full Python and Android tests; the director's whole-branch review and
one fix wave; the exe built and smoke-tested; a beta when the user says.

## Tests that pin it

- Parity: the Windows built-in Dark and Light palettes equal Android's `Dark`/`Light` schemes, read from Theme.kt
  (skipped when the Android source is absent), and the curve colours equal ChartColors.
- Readability: for every built-in and preset theme in light and dark, every text/background pair the app paints
  (text on BG, CARD, FILL, the containers, the accent fills) is at least 4.5:1, with large headings and non-text
  marks at 3:1.
- No literals: no `#RRGGBB` in widget code outside `style.py`/`themes.py` (a test scans `squigmatch/ui/*.py`, with
  a short allow-list for documented exceptions).
- Custom themes: a saved custom theme still loads and produces a palette with every key.
- Glass: the vectors regenerate and the Kotlin test still reproduces them.

## Calls made after the builder check (lead's calls, not the user's)

1. **One shared file for the defaults.** Android's `Dark`/`Light` set only some roles; the rest are Material's
   built-in defaults. So Android writes its fully resolved Dark, Light and Black (`blackened()`) schemes and its
   `ChartColors` light and dark sets to `squigmatch/data/default_scheme.json` (a JVM unit test that regenerates it
   with an environment variable and otherwise asserts it matches, as the Glass vectors do). Windows reads that file
   for its built-in palettes and default curve colours. Android's code does not change; only a test is added.
2. **The mapping.** The list under Phase 1 is complete for role-backed keys. FILL_PRESSED and ACCENT_HOVER stay
   derived by mixing, as `to_windows_palette` does now; INK stays white on dark, black on light. SEGMENT_ON moves
   from primaryContainer to secondaryContainer (Android's segmented buttons and navigation indicator use it).
3. **Warnings.** Warning text already says what it is in words; warnings use tertiary as Android does. "No worse than
   Android" is the bar; no extra icon.
4. **Graph colours.** The app saves them only when the user changes them (`graph.py` `_apply(save=True)`), so users
   who never did get the new defaults; users who did keep theirs. No migration.
5. **Glass vectors** are regenerated by the builder; the Kotlin test recomputes from each entry's own colours, so it
   should pass unchanged. A Kotlin test or fixture change is allowed; Android app code is not.
6. **Old keys removed.** GREEN, ORANGE, YELLOW, RED, PINK, PURPLE, TEAL and INDIGO are deleted from the palettes by
   the end of Phase 1; the no-literal scan covers `squigmatch/ui/*.py` (the "RED" in `squig.py` is a headphone
   name, not a colour).
7. **Pill buttons:** a fixed radius per button class, half that class's fixed height, is fine.

## Calls left to the builder

Exact pixel values for padding and control sizes, provided they follow the tokens; how the per-site semantic
mapping is organised in code; the order of work inside a phase.
