# Glass style (whole app, Windows + Android) — design

Date: 2026-12-09. Status: draft for the user's approval.

## Intent and the why

The user wants SquigMatch's look to have more depth and character, in two directions, across **the whole app**
on both platforms:

- **Glass** (this project): the modern glass style — frosted, see-through panels over a soft colour backdrop;
  simple controls that are still identifiable at a glance.
- **Studio** (a later project, not this one): skeuomorphic — realistic top-left lighting, machined knobs with a
  knurled edge, lit scale ticks and ±12 labels, a glowing value arc, hardware faders with a printed dB scale,
  LCD read-outs, lit beads for the graph balls. Studio will **replace today's look** later.

Order agreed with the user: keep the **current look as the default**, add **Glass** now; Studio replaces Current
afterwards. The user approved both directions from the mockup (`.superpowers/brainstorm/.../control-styles.html`,
local only) as "bang on".

## What the user decided

- A style applies to the **whole app**: windows/screens, panels and cards, buttons, tabs/segments, inputs, the graph
  frame, and the custom controls (knobs, sliders, graph band balls, band chips).
- Glass, as mocked up: frosted cards (white at ~14 % over the backdrop, ~18 px blur, a 1 px bright edge, a bright top
  inner highlight, soft drop shadow); ring knob = track ring + accent value arc + a clear glass cap + a single dot
  pointer; pill slider with an accent fill and a round glass thumb; graph balls = tinted glass beads with a white
  rim, a small highlight and the band number; read-outs in plain bold text (no LCD).
- Windows backdrop: **painted backdrop now** (a soft colour field blurred once and cached, so it works on Windows
  10 and 11); a real Windows 11 desktop blur (Mica/Acrylic) may come **later** as an optional extra.
- Android blur: use the **Haze** library (`dev.chrisbanes.haze`, 2.2.0, released 2026-12-02 on Maven Central).

## Goals

1. A **Style** setting with two values, `current` and `glass`, separate from the colour theme, on both apps
   (Windows Settings window; Android Settings screen / theme editor). Default `current`.
2. Glass works with **every colour theme** (presets, custom themes, light / dark / true black): the backdrop colours
   and the accents (value arcs, slider fills, ball tints) come from the active theme and band colours.
3. Same look on Windows and Android (parity), from one shared set of style values.
4. The structure leaves a clean slot for Studio: every custom control has one drawing function per style.

## Non-goals

- Studio itself (later project). Do not restyle `current` in this project.
- Windows 11 desktop blur (later, optional).
- Changing layouts, sizes or behaviour of any control. Only how things are drawn.
- New colour themes.

## Anti-goals (would make it a failure even if it works)

- Text or values that are hard to read on glass (contrast must stay at least as good as today's: WCAG AA 4.5:1 for
  body text against the frosted panel as rendered, checked on the lightest and darkest backdrops).
- A control that can't be identified at a glance (a knob must read as a knob, a slider as a slider, the selected
  band must stand out).
- Jank: scrolling or dragging a knob/ball noticeably slower than today. Android target: no dropped frames on the
  user's phone while dragging a graph ball (measure with the frame-time overlay / `gfxinfo`); Windows: dragging
  stays as smooth as `current`.
- `current` changing in any way when Glass is off (pixel-for-pixel same; existing GUI tests keep passing).

## Constraints (facts found in the code)

- Windows (PyQt6): colours and the whole style sheet come from `squigmatch/ui/style.py` (`PALETTES`,
  `stylesheet(p)`, `apply(app, theme)`); a theme change restarts the app, so a style change may do the same.
  Custom painters with `paintEvent`: `eq_editor.py` (Knob ~355-503, graph/balls ~625), `widgets.py` (96, 286
  GrabSlider, 441), `band_colours.py` (67, 89), `device_tab.py` 242, `loading.py` (105, 129, 238). The main
  graph is pyqtgraph (`graph.py`). Qt has no live backdrop blur for widgets, hence the painted backdrop.
- Android (Compose, minSdk 24, Compose BOM 2026.11.01, Kotlin 2.4.21): themes in `ui/theme/` (ThemeSpec,
  TonalPalette, ThemeStore, ThemeEditor); custom drawing in `eq/EqBandViews.kt` (Knob, drawKnobBody/Value),
  `eq/EqGraph.kt`, `chart/` (ResponseChart, CompareChart); stock M3 `Slider`s in FitCard, AbCard, Compare*,
  EqEditorScreen, ThemeEditor. Real blur needs Android 12 (API 31); below that Haze falls back to a translucent
  tint (to verify against Haze 2.2.0 docs while building).
- Shared data pattern already exists: `squigmatch/data/themes.json` is read by Python and packed into the APK's
  assets (`android/app/build.gradle.kts` ~line 114-118) and read by `ThemeSpecs.presets`. Style values follow the
  same pattern.
- Tests: Python GUI tests run Qt scripts offscreen; Android has JVM unit tests (no screenshot tests).

## Approaches considered (Windows backdrop)

1. **Painted backdrop** — each window paints a theme-coloured soft field (2-3 large radial colour blobs from the
   theme's primary/secondary/tertiary over its background), blurred once into a cached pixmap per window size;
   panels paint semi-transparent on top. Works on Win 10/11, identical everywhere, cheap. Glass blurs the app's own
   backdrop, not the desktop.
2. **Windows 11 Mica/Acrylic** (DWM system backdrop) — real desktop blur, but Windows 11 only, needs translucent Qt
   windows (known flicker/redraw problems with many widgets) and slower repaints. High risk app-wide.
3. **1 now, 2 later as an option** — **chosen by the user.**

Android: write our own backdrop blur vs **Haze** — **Haze chosen** (the user's condition: less time and tokens,
and performance at least as good). Haze already does what a hand-written version would have to re-implement
(record what is behind each panel into a graphics layer, blur, clip). Performance is to be **measured** on the
user's phone, not assumed.

## The design

### Shared style values — `squigmatch/data/styles.json` (new)

```json
{"schema": 1,
 "styles": {
  "current": {},
  "glass": {
    "panel_alpha_dark": 0.14, "panel_alpha_light": 0.55, "blur_px": 18, "radius_px": 18,
    "edge_alpha": 0.35, "top_highlight_alpha": 0.45, "shadow_alpha": 0.25, "shadow_blur_px": 24,
    "backdrop": {"blobs": [["primary", 0.15, 0.20, 0.45], ["secondary", 0.85, 0.30, 0.45],
                           ["tertiary", 0.50, 0.95, 0.55]]},
    "knob": {"track_alpha": 0.25, "arc_width_px": 7, "cap_top_alpha": 0.55, "cap_bottom_alpha": 0.12},
    "ball": {"fill_alpha": 0.55, "rim_px": 1.5, "highlight_alpha": 0.6}
  }}}
```
Values are the mockup's; the builder may tune them once seen in the real app (keep both apps in step). Python
reads it in `style.py`; Android packs it into assets like themes.json and parses it in `ui/theme/`. A unit test on
each side checks they read the same numbers from the same file.

### Windows

- `style.py`: `STYLES = ("current", "glass")`, `set_style(name)`; `stylesheet(p, style)` emits the Glass QSS
  (transparent window backgrounds where the backdrop shows, rgba panel fills, 1 px light borders, radius) only
  when style == "glass"; with "current" the output is byte-identical to today (test).
- A `GlassBackdrop` painter: each top-level window (main window, settings, preset library, dialogs) paints the
  cached blurred blob field behind its content (recomputed on resize, debounced). Panels/cards draw their own
  frosted fill + edge + top highlight + shadow (a shared helper), because QSS alone can't do the inner highlight.
- Custom painters: each gets `paint_current(...)` (today's code, moved unchanged) and `paint_glass(...)`, chosen by
  the active style: EQ Knob, EQ graph balls and curve frame, GrabSlider, band chips/swatches, device-tab painter,
  loading screen. pyqtgraph graph: transparent background + glass frame in Glass.
- Settings window: a "Style" segmented choice (Current / Glass) next to the theme choice; changing it restarts like
  a theme change. Saved in the same settings file as the theme.

### Android

- Add `dev.chrisbanes.haze:haze` 2.2.0 (via libs.versions.toml). If it doesn't build with Compose BOM
  2026.11.01 / Kotlin 2.4.21, stop and report (fallback: hand-written blur — a new decision for the user).
- `ui/theme/`: a `StyleSpec` read from the assets' styles.json and a `LocalStyle` CompositionLocal next to the
  colour scheme; a `GlassBackdrop` composable (theme blob field, drawn once per size) at the root of each screen as
  the Haze source; a `GlassSurface` composable (Haze child: blur + tint + edge + highlight + shadow) used in place of
  `Surface`/`Card` where the style is glass.
- Custom drawing gets a glass path: Knob (EqBandViews), EQ graph balls (EqGraph), charts' frame; stock M3 Sliders get
  glass colours/thumb through a small `StyledSlider` wrapper used everywhere a Slider is used.
- Settings / theme editor: "Style" choice (Current / Glass), saved with the theme state; applies immediately
  (Compose recomposes; no restart).

### Behaviour that must not change

All sizes, hit targets, gestures, layouts, keyboard handling, and every `current` pixel.

## Testing and checks

- Python: `stylesheet(p, "current")` equals today's output for every theme; Glass QSS is generated for every
  theme without error; styles.json parses and has every key; offscreen GUI smoke that each window builds in Glass.
- Android: JVM tests for StyleSpec parsing (same values as Python), contrast check of text roles over the glass
  tint for every preset theme (light and dark), and that `current` maps to the old composables.
- Manual (user): screenshots of every tab in Glass on Windows and the phone; drag a graph ball and a knob with the
  frame-time overlay on (Android) — report numbers.
- Full suites + exe smoke test + APK build, as for every release.

## Calls made after the builder check (lead's calls, the user can overrule)

1. **Windows panels are frosted by QSS, not by subclassing.** Fact: `style.stylesheet` already sets
   `QWidget { background: transparent; }` and every card is `QFrame#card`; only `QMainWindow > QWidget`, `QDialog`
   and the root tab stack paint `BG`. Glass makes those three transparent (the backdrop shows), gives `QFrame#card`,
   `QFrame#stat`, pills, inputs, tabs/segments rgba fills plus a light 1 px border and a lighter top border for the
   highlight. Drop shadows only on top-level cards (QGraphicsDropShadowEffect is costly; skip it if it slows
   scrolling). Graphs that call `setBackground(style.CARD)` (compare_graph, eq_editor, fit_dialog) use a semi-opaque
   card colour in Glass.
2. **"Blur" on Windows** = the backdrop blob field is blurred once (by `blur_px` × 4, so it is soft); panels are a
   translucent fill over it. Nothing behind a panel moves, so no live blur is needed. `blur_px` is the live blur
   radius only on Android.
3. **Android 7-11 (API 24-30):** Glass is offered there too; Haze's fallback (tint, no blur) is the look. Performance
   on the user's phone is a **report-back item**, not a gate; if dragging stutters, first lower `blur_px`, then turn
   blur off while a drag runs.
4. **Contrast:** one global set of values, plus an automatic safety: for each theme the panel alpha is raised (in
   0.05 steps, up to 0.85) until body text reaches 4.5:1 over the panel on the backdrop's lightest blob; a test checks
   every preset. Light vs dark is the theme's own family/`dark` flag, not computed.
5. **Style change on Windows restarts the app** (same as a theme change today); Android applies it at once.
6. **Dialogs, sheets, menus:** Windows dialogs paint their own backdrop like windows. Android dialogs, bottom sheets
   and menus get the frosted tint without blur (they are separate windows); top app bar and bottom navigation are
   GlassSurfaces over the screen's backdrop. Snackbars stay as they are.
7. **Graph plot areas** are frosted panels (semi-opaque fill, backdrop faintly visible); grid and curves are never
   drawn straight on the blob field, for legibility.
8. **Parity** = the same values and the same visual design; a close visual match is enough, checked by the user on
   screenshots, not pixel comparison.
9. Style is saved next to the theme in each app's settings; existing users get `current`; styles.json `schema` must
   equal 1.

## Left to the builder

Exact QSS selectors, the backdrop blur method on Windows (e.g. downscale + Gaussian via QImage, or a
`QGraphicsBlurEffect` rendered once to a pixmap), where each GlassSurface replaces a Card, the order of work, and
small visual tuning of the style values (kept identical across both apps).

## Later (separate projects)

Studio style (replaces Current); optional Windows 11 Mica/Acrylic backdrop for Glass.
