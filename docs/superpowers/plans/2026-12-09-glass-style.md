# Glass Style Implementation Plan

**Done:** released in 9.1.0. The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A "Style" setting (Current / Glass) that gives the whole Windows and Android app a frosted-glass look, with today's look unchanged as the default.

**Architecture:** One shared values file (`squigmatch/data/styles.json`) read by both apps. Windows: a pure-Python spec module, a Glass branch of the QSS generator, a cached painted backdrop behind each top-level window, and a `paint_glass` path in each custom painter. Android: the same file packed into assets, a `StyleSpec` + `LocalStyle`, Haze for backdrop blur, `GlassSurface`/`StyledSlider` composables and glass paths in the custom-drawn controls.

**Tech Stack:** Python 3.10, PyQt6, pyqtgraph; Kotlin 2.4.21, Jetpack Compose (BOM 2026.11.01), Haze `dev.chrisbanes.haze:haze:2.2.0`.

**Spec:** `docs/superpowers/specs/2026-12-09-glass-style-design.md` (read it, including "Calls made after the builder check").

## Global Constraints

- Style ids: `"current"` and `"glass"`; default `"current"`; existing users get `"current"`.
- With style `current`, every pixel and `style.stylesheet(...)` output is identical to today.
- Glass values (verbatim): panel_alpha_dark 0.14, panel_alpha_light 0.55, blur_px 18, radius_px 18, edge_alpha 0.35, top_highlight_alpha 0.45, shadow_alpha 0.25, shadow_blur_px 24; backdrop blobs `[["primary",0.15,0.20,0.45],["secondary",0.85,0.30,0.45],["tertiary",0.50,0.95,0.55]]` (role, x, y, radius as fractions of the window); knob track_alpha 0.25, arc_width_px 7, cap_top_alpha 0.55, cap_bottom_alpha 0.12; ball fill_alpha 0.55, rim_px 1.5, highlight_alpha 0.6. `schema` must equal 1.
- Contrast: body text ≥ 4.5:1 over the frosted panel on the lightest backdrop blob; panel alpha is raised in 0.05 steps up to 0.85 until it passes.
- Light vs dark = the theme's family (`light` vs `dark`/`black`), never computed.
- No change to sizes, hit targets, gestures, layouts or behaviour.
- Windows: a style change restarts the app (like a theme change). Android: applies immediately.
- Windows backdrop blob field is blurred once at `blur_px × 4` and cached per window size; Android uses `blur_px` as Haze's live blur radius.
- Android API 24-30: Glass is offered; Haze's no-blur tint fallback is the look.
- Commits: `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`, message ending with a blank line and `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Work on `beta`; do not push. Use `py -3.10`.
- Tests: `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q -p no:cacheprovider tests`; Android from `android/`: `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q testDebugUnitTest`.

## Review Focus

1. **Extreme custom themes** (a near-white or near-black seed colour, true black): Glass text must stay readable. Pinned by the every-preset + extreme-seed contrast tests in Tasks 1 and 7.
2. **Switching back to Current** must restore today's look exactly. Pinned by the byte-identical QSS test (Task 2) and the "current maps to old composables" test (Task 8).
3. **Missing or broken styles.json** (deleted, bad JSON, wrong schema, missing key) must fall back to Current with a logged warning, never crash at start-up. Pinned in Tasks 1 and 7.
4. **Resizing / maximising a window** repeatedly must not re-blur on every resize event or leak pixmaps. Pinned by the backdrop-cache test in Task 3.
5. **Older Android phones (API < 31)** must render Glass without crashing (tint only). Pinned by a JVM test of the fallback decision in Task 8 and the user's phone check in Task 11.

---

### Task 1: Shared Glass values and the pure-Python spec

**Files:**
- Create: `squigmatch/data/styles.json` (the values in Global Constraints, `"current": {}`)
- Create: `squigmatch/ui/glass_spec.py` (no Qt imports)
- Test: `tests/test_glass_spec.py`

**Interfaces:**
- Produces: `STYLES = ("current", "glass")`; `load_styles(path: Path | None = None) -> dict` (returns `{"current": {}, "glass": {...}}`; on any problem logs a warning and returns `{"current": {}}`); `glass_values() -> dict | None` (cached; None when glass is unavailable); `contrast_ratio(fg_hex: str, bg_hex: str) -> float` (WCAG 2.x); `composite(top_hex: str, alpha: float, under_hex: str) -> str`; `safe_panel_alpha(text_hex: str, panel_hex: str, backdrop_hexes: list[str], start: float) -> float` (raises alpha by 0.05 up to 0.85 until `contrast_ratio(text, composite(panel, a, b)) >= 4.5` for every backdrop colour b; returns 0.85 if never).

- [ ] **Step 1: Write the failing tests**
  - `test_file_has_every_key`: `load_styles()["glass"]` has every key from Global Constraints with those exact values; `schema` 1.
  - `test_broken_file_falls_back` (parametrised: missing file, `"{"`, `{"schema": 2, ...}`, glass without `blur_px`): `load_styles(tmp)` == `{"current": {}}`.
  - `test_contrast_ratio_known_values`: `contrast_ratio("#000000", "#FFFFFF") == pytest.approx(21.0)`; `contrast_ratio("#777777", "#FFFFFF") == pytest.approx(4.48, abs=0.01)`.
  - `test_safe_alpha_raises_until_readable`: white text, white panel, backdrops `["#FFD6E6"]`, start 0.14 → result ≥ 0.14 and the composite reaches 4.5:1 or the result is 0.85; dark text on a dark panel is likewise raised.
- [ ] **Step 2: Run** `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q -p no:cacheprovider tests/test_glass_spec.py`; expected: fails (module missing).
- [ ] **Step 3: Implement** `styles.json` and `glass_spec.py` with the interfaces above (validation: every glass key present and numeric, `schema == 1`).
- [ ] **Step 4: Run** the test file; expected: all pass.
- [ ] **Step 5: Commit** `Glass: shared style values and contrast helpers`.

### Task 2: Windows style setting and the Glass style sheet

**Files:**
- Modify: `squigmatch/ui/ui_settings.py` (next to `load_theme`, ~114), `squigmatch/ui/style.py` (`stylesheet` ~105, `apply` ~241), `squigmatch/ui/main_window.py:66`
- Test: `tests/test_glass_qss.py`

**Interfaces:**
- Consumes: `glass_spec.STYLES`, `glass_spec.glass_values()`, `glass_spec.safe_panel_alpha`.
- Produces: `ui_settings.load_style() -> str` (setting key `"style"`; unknown/missing → `"current"`), `ui_settings.save_style(name: str) -> bool`; `style.STYLE_ID: str`, `style.set_style(name: str) -> None` (unknown or glass unavailable → `"current"`), `style.is_glass() -> bool`; `style.stylesheet(p: dict, style_name: str = "current") -> str`; `style.apply(app, theme=None, style_name=None)`; `style.glass_panel_alpha() -> float` (contrast-safe alpha for the active theme).

- [ ] **Step 1: Write the failing tests**
  - `test_current_qss_is_byte_identical`: for every name in `style.THEMES`, `style.stylesheet(style.palette(t), "current") == style.stylesheet(style.palette(t))` and equals a golden copy captured from the unmodified function (capture it in the test module by calling the function before the change is made — commit the golden text as `tests/data/qss_current_<theme>.txt`).
  - `test_glass_qss_for_every_theme`: for each theme, Glass QSS contains `QFrame#card` with an `rgba(` background, `border-radius: 18px`, and `QMainWindow > QWidget` with `background: transparent`.
  - `test_style_setting_round_trip`: `save_style("glass")` then `load_style() == "glass"`; a stored `"weird"` loads as `"current"`.
- [ ] **Step 2: Run** them; expected: fail.
- [ ] **Step 3: Implement.** Glass QSS per spec call 1: transparent `QMainWindow > QWidget`, `QDialog`, root tab stack; rgba fills (panel colour = theme `CARD`, alpha = `glass_panel_alpha()`) for `QFrame#card`, `QFrame#stat`, pills, inputs, tabs/segments; 1 px border `rgba(INK-or-white, edge_alpha)`; `border-top` lighter by `top_highlight_alpha`; radius `radius_px`. `main_window.py:66` passes `ui_settings.load_style()`.
- [ ] **Step 4: Run** the tests plus `tests/test_themes.py`; expected: pass.
- [ ] **Step 5: Commit** `Glass (Windows): style setting and style sheet`.

### Task 3: Windows painted backdrop

**Files:**
- Create: `squigmatch/ui/glass_paint.py`
- Modify: `squigmatch/ui/main_window.py`, the `QDialog` subclasses that are top-level windows (settings_window, preset_window, library_window, fit_dialog, theme_editor, rig_converter)
- Test: `tests/test_glass_paint.py`

**Interfaces:**
- Consumes: `glass_spec.glass_values()`, `style.is_glass()`, theme colours.
- Produces: `backdrop_pixmap(size: QSize, colours: dict[str, str], values: dict) -> QPixmap` (cached by `(w, h, colours)`; blobs from `values["backdrop"]["blobs"]`, roles primary/secondary/tertiary mapped to `ACCENT`/`TEAL`/`PINK` in Windows palettes — note the mapping in a comment; blurred at `blur_px * 4`, e.g. downscale ×8 + smooth upscale); `install_backdrop(window: QWidget) -> None` (no-op unless `style.is_glass()`; paints the pixmap under the window's content, re-rendering at most once per 150 ms of resizing); `paint_frosted(p: QPainter, rect: QRectF, colours: dict, values: dict, radius: float | None = None) -> None` (fill + edge + top highlight; used by custom painters).

- [ ] **Step 1: Write the failing tests**
  - `test_backdrop_is_cached`: two calls with the same size and colours return the same `cacheKey()`; a different size gives a new pixmap; the cache holds at most 4 entries.
  - `test_resize_storm_renders_once`: a window with `install_backdrop`, resized 30 times within 100 ms, then events processed past 150 ms → the render function was called ≤ 2 times (monkeypatch a counter).
  - `test_noop_in_current`: with style current, `install_backdrop` leaves the window untouched (no event filter installed).
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement** `glass_paint.py`; call `install_backdrop` for the main window and each top-level dialog listed.
- [ ] **Step 4: Run** the tests; expected: pass.
- [ ] **Step 5: Commit** `Glass (Windows): painted, cached backdrop behind windows and dialogs`.

### Task 4: Windows custom painters in Glass

**Files:**
- Modify: `squigmatch/ui/eq_editor.py` (Knob ~355-503; Badge ~605-640; the EQ graph band handles/balls and `self.view.setBackground(style.CARD)` ~185), `squigmatch/ui/widgets.py` (Switch paint ~96, GrabSlider ~233-366, RaisedFrame ~367-460), `squigmatch/ui/band_colours.py` (Swatch ~67, RampPreview ~89), `squigmatch/ui/device_tab.py:242`, `squigmatch/ui/loading.py` (105, 129, 238), `squigmatch/ui/compare_graph.py:36`, `squigmatch/ui/fit_dialog.py:111`, `squigmatch/ui/graph.py` (plot background)
- Test: `tests/test_glass_widgets.py`

**Interfaces:**
- Consumes: `style.is_glass()`, `glass_paint.paint_frosted`, `glass_spec.glass_values()`.
- Produces: in each painter, today's body moved unchanged into `_paint_current(self, p)` and a new `_paint_glass(self, p)`; `paintEvent` picks by `style.is_glass()`. Glass looks (from the approved mockup): Knob = track ring (white at `track_alpha`) + accent value arc `arc_width_px` + glass cap gradient `cap_top_alpha`→`cap_bottom_alpha` + white rim + one dot pointer; GrabSlider = pill track, accent fill, round glass thumb; balls/Badge = band colour at `fill_alpha`, white rim `rim_px`, small highlight at `highlight_alpha`, band number in white bold; graphs = frosted plot area (`paint_frosted` colour at the safe alpha), grid and curves never directly on the blobs.

- [ ] **Step 1: Write the failing test** `test_every_painter_renders_in_both_styles`: offscreen, for style current and glass, build each widget above, `grab()` it at its normal size; assert no exception and that the glass and current images differ for each widget.
- [ ] **Step 2: Run**; expected: fail (no glass path).
- [ ] **Step 3: Implement** the split and the glass paths.
- [ ] **Step 4: Run** the new test and `tests/test_eq_editor.py tests/test_graph_ui.py tests/test_device_tab.py tests/test_loading.py`; expected: pass.
- [ ] **Step 5: Commit** `Glass (Windows): knobs, sliders, balls, chips and graphs`.

### Task 5: Windows Settings "Style" choice

**Files:**
- Modify: `squigmatch/ui/settings_window.py` (theme row ~103-117, `_on_theme` ~340 as the pattern)
- Test: `tests/test_settings_ui.py`

**Interfaces:**
- Consumes: `ui_settings.load_style/save_style`, `style.STYLES`, existing `_ask_restart(text)`.
- Produces: `self.style_seg` (Segmented `["Current", "Glass"]`) under the theme segmented control; `_on_style(index: int)` saves and calls `_ask_restart("The Glass style")` / `("The Current style")`; does nothing when the choice is unchanged; Glass segment disabled with tooltip "styles.json is missing or damaged" when `glass_values()` is None.

- [ ] **Step 1: Write the failing test** `test_style_choice_saves_and_asks_restart`: offscreen Settings window, click "Glass" → `load_style() == "glass"` and the restart prompt was shown (monkeypatched); clicking the current choice again shows no prompt.
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `tests/test_settings_ui.py`; expected: pass.
- [ ] **Step 5: Commit** `Glass (Windows): Style choice in Settings`.

### Task 6: Android — shared values in assets and StyleSpec

**Files:**
- Modify: `android/app/build.gradle.kts` (~114-118: the `syncThemes` copy also takes `squigmatch/data/styles.json`)
- Create: `android/app/src/main/java/app/squigmatch/android/ui/theme/StyleSpec.kt`
- Test: `android/app/src/test/java/app/squigmatch/android/ui/theme/StyleSpecTest.kt`

**Interfaces:**
- Produces: `data class GlassValues(panelAlphaDark: Float, panelAlphaLight: Float, blurPx: Float, radiusPx: Float, edgeAlpha: Float, topHighlightAlpha: Float, shadowAlpha: Float, shadowBlurPx: Float, blobs: List<Blob>, knob: KnobValues, ball: BallValues)` with `Blob(role: String, x: Float, y: Float, r: Float)`; `object StyleSpecs { const val CURRENT = "current"; const val GLASS = "glass"; fun parse(json: String): GlassValues? }` (null on any problem, same rules as Python); `fun contrastRatio(fg: Int, bg: Int): Double`; `fun safePanelAlpha(text: Int, panel: Int, backdrops: List<Int>, start: Float): Float` (same algorithm as Task 1).

- [ ] **Step 1: Write the failing tests** (read the repo file like `ThemeTest.kt` does: `File("../../squigmatch/data/styles.json")`): `parsesTheSharedFileWithTheSameValues` (every value equals Global Constraints); `brokenFilesGiveNull` (bad JSON, schema 2, missing blurPx); `contrastMatchesPython` (`contrastRatio(0xFF000000, 0xFFFFFFFF) == 21.0`, `0xFF777777` on white ≈ 4.48); `safeAlphaMatchesPython` (the Task 1 cases give the same numbers).
- [ ] **Step 2: Run** the Android unit tests; expected: fail.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**; expected: pass.
- [ ] **Step 5: Commit** `Glass (Android): shared style values in assets`.

### Task 7: Android — setting, Haze, LocalStyle, backdrop and GlassSurface

**Files:**
- Modify: `android/gradle/libs.versions.toml`, `android/app/build.gradle.kts` (add `haze`), `ui/AppSettings.kt` (`style: String = "current"`, key `"style"`, values `StyleSpecs.CURRENT/GLASS`), `ui/Theme.kt` (`SquigMatchTheme(..., style: String = "current")` provides `LocalStyle`), `MainActivity.kt` (pass `settings.style`)
- Create: `ui/theme/Glass.kt`
- Test: `android/app/src/test/java/app/squigmatch/android/ui/theme/GlassLogicTest.kt`

**Interfaces:**
- Consumes: `StyleSpecs`, `GlassValues`, `safePanelAlpha`.
- Produces: `data class StyleState(name: String, glass: GlassValues?)` and `val LocalStyle = staticCompositionLocalOf { StyleState("current", null) }`; `val StyleState.isGlass: Boolean` (name == glass && glass != null); `@Composable fun GlassBackdrop(modifier: Modifier = Modifier, content: @Composable () -> Unit)` (draws the blob field from `colorScheme.primary/secondary/tertiary` over `background`, is the Haze source; current → just `content()`); `@Composable fun GlassSurface(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(radiusPx.dp), content: @Composable () -> Unit)` (Haze child with blur `blurPx`, tint = surface colour at the safe alpha, 1 dp edge, top highlight, shadow; current → `Surface(modifier, shape)`); `fun glassPanelAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues): Float`; `fun useLiveBlur(sdkInt: Int): Boolean` (= sdkInt >= 31).

- [ ] **Step 1: Write the failing tests**: `styleSettingRoundTrips` (AppSettings saves/loads "glass"; unknown → "current"); `glassNeedsValues` (`StyleState("glass", null).isGlass == false`); `blurOnlyFrom31` (`useLiveBlur(30) == false`, `useLiveBlur(31) == true`); `everyPresetIsReadableInGlass` (for every preset in the shared themes.json, light and dark, plus extreme seeds `#FAFAFA` and `#050505`: `contrastRatio(onSurface, composite(surface, glassPanelAlpha(...), blobColour)) >= 4.5` for every blob, or alpha == 0.85).
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement**; if Haze 2.2.0 fails to resolve or compile with this BOM/Kotlin, stop and report (spec: a new decision for the user).
- [ ] **Step 4: Run** unit tests and `./gradlew.bat --no-daemon -q assembleDebug`; expected: pass.
- [ ] **Step 5: Commit** `Glass (Android): style setting, Haze backdrop and GlassSurface`.

### Task 8: Android — screens and surfaces in Glass

**Files:**
- Modify: `ui/App.kt` (root Scaffold ~157, top bar, bottom navigation), `compare/CompareScreen.kt:133`, `device/DeviceScreen.kt:182`, `eq/EqEditorScreen.kt:166`, `presets/PresetLibraryScreen.kt:160`, cards in `ui/` (FitCard, ResultCard, SideCard, Components), dialogs/sheets (ColourSheet, ExportSheet, compare/CompareSheets, AlertDialogs)
- Test: `android/app/src/test/java/app/squigmatch/android/ui/theme/GlassLogicTest.kt` (extend)

**Interfaces:**
- Consumes: `GlassBackdrop`, `GlassSurface`, `LocalStyle`.
- Produces: each Scaffold wrapped in `GlassBackdrop` with `containerColor = Transparent` in glass; cards, top bar and bottom bar via `GlassSurface`; dialogs/sheets/menus get the tint (surface at the safe alpha, edge, highlight) with no blur (spec call 6); snackbars unchanged. Add `fun containerFor(style: StyleState, normal: Color): Color` (Transparent in glass, `normal` otherwise).

- [ ] **Step 1: Write the failing test** `currentKeepsOldContainers`: `containerFor(StyleState("current", null), c) == c`; `containerFor(StyleState("glass", v), c) == Color.Transparent`.
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement** across the files listed.
- [ ] **Step 4: Run** unit tests and `assembleDebug`; expected: pass.
- [ ] **Step 5: Commit** `Glass (Android): screens, cards, bars and sheets`.

### Task 9: Android — controls in Glass

**Files:**
- Modify: `eq/EqBandViews.kt` (Knob ~185, drawKnobBody ~282, drawKnobValue ~363), `eq/EqGraph.kt` (band balls), `chart/ResponseChart.kt`, `chart/CompareChart.kt` (plot frame); every `Slider(` call (`audio/AbCard.kt:145`, `compare/CompareRefs.kt:125`, `compare/CompareSheets.kt:138`, `eq/EqEditorScreen.kt:634`, `ui/FitCard.kt:295`, `ui/theme/ThemeEditor.kt:262,267,320`)
- Create: `ui/StyledSlider.kt`
- Test: `android/app/src/test/java/app/squigmatch/android/eq/KnobGlassTest.kt`

**Interfaces:**
- Consumes: `LocalStyle`, `GlassValues.knob/ball`.
- Produces: `@Composable fun StyledSlider(...)` with the same parameters as M3 `Slider` that every call site uses (glass: pill track, accent fill, round glass thumb; current: plain `Slider`); `drawKnobGlass(g: KnobGeometry, f: Float, bipolar: Boolean, accent: Color, v: KnobValues)` next to the current draw functions; balls drawn as in Task 4's Glass description; `fun knobArcSweep(f: Float, bipolar: Boolean): Pair<Float, Float>` (start and sweep in degrees, the same 270° scale as today's knob).

- [ ] **Step 1: Write the failing test** `arcSweepMatchesCurrentScale`: `knobArcSweep(0.5f, true)` = zero sweep from the top; `knobArcSweep(1f, true)` sweeps +135°; `knobArcSweep(0f, false)` = zero sweep from −135°.
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement**; replace every `Slider(` call site with `StyledSlider(`.
- [ ] **Step 4: Run** unit tests and `assembleDebug`; `grep -rn " Slider(" android/app/src/main/java` shows only `StyledSlider.kt`.
- [ ] **Step 5: Commit** `Glass (Android): knobs, sliders, balls and chart frames`.

### Task 10: Android Settings "Style" choice

**Files:**
- Modify: `ui/SettingsScreen.kt` (theme section ~209-240), its view model (`vm.setTheme` as the pattern)
- Test: extend `GlassLogicTest.kt`

**Interfaces:**
- Consumes: `AppSettings.style`, `StyleSpecs`.
- Produces: a "Style" choice (Current / Glass) above "Colour theme", applied at once; `vm.setStyle(name: String)`; Glass disabled with the caption "Glass isn't available: the style values couldn't be read." when values are null.

- [ ] **Step 1: Write the failing test** `setStyleSavesAndIgnoresUnknown` (view-model level, as existing settings tests do).
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** unit tests; expected: pass.
- [ ] **Step 5: Commit** `Glass (Android): Style choice in Settings`.

### Task 11: Whole-branch verification and hand-over

- [ ] **Step 1:** Full Python suite; expected `0 failed`. Android unit tests and `lintVitalRelease`; expected success.
- [ ] **Step 2:** `py -3.10 packaging/build.py` then `py -3.10 packaging/smoke_test.py dist`; expected "All smoke tests passed". `packaging/build_android.py`; expected the APK.
- [ ] **Step 3:** Screenshots in Glass of every Windows tab and window (offscreen `grab()` script into the local release folder, not the repo) for the user; ask the user to install the APK and report screenshots plus frame times while dragging a graph ball and a knob (Developer options → Profile HWUI rendering, or `adb shell dumpsys gfxinfo app.squigmatch.android`).
- [ ] **Step 4:** CHANGELOG `[Unreleased]` → Added: "A Glass style for the whole app (Windows and Android): frosted panels over a soft colour backdrop, glass knobs, sliders and band balls. Choose it in Settings → Style; the current look stays the default." Commit; local publish + backup per the project's routine.
