# Theme Gallery Implementation Plan

**Done:** released in 9.1.0. The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A live, always-readable Appearance gallery (Flat/Glass × Dark/Black/Light × themes subtle → colourful), a hint of depth, and the Windows polish pass, with Android at parity on the shared data.

**Architecture:**
- Shared theme data (names, colourfulness, Glass wash caps) lives in `squigmatch/data`, and both apps read it.
- On Windows, a single `style.apply_look()` switches the palette, QSS and Glass state, then emits `look_changed`. Widgets that fix colours when built restyle on that signal.
- The gallery replaces the Settings Theme row, the Style row and the Themes… dialog.

**Tech Stack:** Python 3.10, PyQt6/QSS, pyqtgraph; Kotlin/Compose (Android parity).

**Spec:** `docs/superpowers/specs/2026-12-13-theme-gallery-design.md` (read "Calls made after the builder check").

## Global Constraints

- **Git:** work on branch `beta`. Commit with `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`, ending the message with a blank line then `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Never push.
- **Theme data:** theme ids never change. `themes.generate_roles` and Android `Tonal.roles` don't change. Colourfulness never changes roles.
- **Contrast:** text must be ≥4.5:1, and identifying marks (track, thumb, outline) ≥3:1, on every surface, for every offered theme × material × mode.
- **Speed:** dragging a ball, knob or slider must not get slower. Don't add per-frame work to drag paths.
- **Regenerating test data:** when a task changes painting or QSS, it regenerates, on purpose, the Current pixel refs (`GLASS_WRITE_REFS=1`), the QSS goldens (a script writing `style.stylesheet(style.palette(t), "current")` per theme, LF endings) and the Glass vectors (`GLASS_WRITE_VECTORS=1`) where they change. Look at every regenerated image before committing.
- **Python tests:** `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q -p no:cacheprovider tests` must finish, and the report must give its final line. `QT_QPA_PLATFORM=offscreen py -3.10 packaging/test_single_file.py` must pass. Tests that read source files must skip when the source is absent.
- **Android tests:** from `android/`, run `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q --no-build-cache cleanTestDebugUnitTest testDebugUnitTest`, and count only result XMLs timestamped after your last edit. Gradle's cache replays stale results because Python files are not its inputs.
- **Screenshots:** use real fonts with `QT_QPA_FONTDIR=C:/Windows/Fonts`.
- **Android parity:** `android/app/src/test/.../GlassControlsTest.kt` asserts exact Python source strings. Never change the text of a line it asserts.

## Review Focus

1. A live switch from Glass to Flat and back, mid-session with curves loaded, must leave no stale colours, Glass filters or strip boxes, and must lose no state.
2. Settings and custom themes saved by 9.1.0-beta.9 must load, and a "style": "current" value must read as Flat.
3. Each theme × material × mode combination must keep text readable over the capped wash, panels, strips, pills, inputs and fills. Colourful themes in Light are the risk.
4. Open dialogs and secondary windows must restyle on a live switch: the Settings dialog itself, the full-screen graph, the Presets window and the fit dialog.
5. Drag performance must hold with depth shadows on: cards repainting under a dragged ball must not repaint their shadows every frame.

---

### Task 1: Shared theme data, colourfulness and the Glass wash cap

**Files:**
- `squigmatch/data/themes.json`: names Graphite and Slate, and `colourfulness` on each preset.
- `squigmatch/data/styles.json`: add `"wash_cap": [0.20, 0.32, 0.44, 0.55]` under `glass.backdrop`.
- `squigmatch/ui/glass_spec.py`, `squigmatch/ui/style.py` and `squigmatch/ui/themes.py`: parse the new fields, and give custom themes their default colourfulness.
- `tests/test_glass_vectors.py`: each entry gains `colourfulness` and the capped results. Regenerate the vectors.
- Android: `ui/theme/StyleSpec.kt` and `GlassMath.kt` (the cap in the peak search), the theme preset parsing, and `Glass.kt` (backdrop peak uses the cap). Tests: `StyleSpecTest`, `ThemeTest`.

**Interfaces:**
- Produces `themes.colourfulness(spec) -> int`, returning 0–3. It is the preset's value, or 1 for a custom theme (3 if its variant is colourful).
- Produces `glass_spec.backdrop_peak_alpha(texts, blobs, bg, start, floor=0.10)`. It is unchanged; callers pass `start = min(stops[0], wash_cap[level])`.
- Produces Kotlin `backdropPeakAlpha` with the same start rule.

- [ ] **Step 1: Write the failing tests**
  - `test_presets_have_colourfulness_in_gallery_order`: the order is mono, high-contrast, default, ocean, forest, sunset, colourful; the levels are 0, 0, 1, 1, 2, 3, 3.
  - `test_names`: mono is Graphite and default is Slate.
  - `test_wash_cap_bounds_the_peak`: for every preset, Glass peak ≤ cap[level].
  - `test_custom_theme_colourfulness_default`.
  - Kotlin `glassMathMatchesSharedVectors` must still pass after regeneration.
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement on both platforms.
- [ ] **Step 4:** Regenerate the vectors. Run the full Python suite, the single-file test and Android uncached; expect them to pass.
- [ ] **Step 5: Commit** `Themes: Graphite and Slate names, colourfulness 0-3, Glass wash capped by colourfulness (Windows and Android)`.

### Task 2: Live theme engine (Windows)

**Files:**
- `squigmatch/ui/style.py`: `apply_look`, `look_changed`, and Glass install/uninstall.
- `squigmatch/ui/glass_paint.py`: an uninstall path.
- Every widget that bakes a colour at build time: grep `setStyleSheet(f` with palette values, and `pg.mkPen`/`mkBrush`/`setBackground` with `style.`.
- `squigmatch/ui/main_window.py`.
- Tests: `tests/test_live_look.py`.

**Interfaces:**
- Produces `style.apply_look(app, material: str, mode: str, theme_id: str) -> None`. `material` is `"flat"` or `"glass"`, `mode` is `"dark"`, `"black"` or `"light"`, and `theme_id` is a preset or custom id. It sets the palette globals and QSS, installs or uninstalls Glass, re-applies the dark title bar on every top-level window, sets plot backgrounds, then emits `style.LOOK.changed`.
- `style.LOOK` is a QObject with `changed = pyqtSignal()`.
- `style.STYLE_ID` reads "flat" for the old "current". `ui_settings.load_style` maps a saved "current" to "flat".
- Widgets restyle by connecting to `style.LOOK.changed` and re-running their colour setup. One small helper, `style.on_look(widget, fn)`, connects and disconnects with the widget's lifetime.

- [ ] **Step 1: Write the failing tests**
  - `test_live_switch_matches_fresh_build`: covers dark-flat → light-glass, light-glass → black-flat, black-flat → dark-glass, and a colourful preset. Build the MainWindow in A, load a source and target from fixtures if the tests have any, otherwise the empty state. Call `apply_look` to B, process events, and grab. That image must equal a fresh MainWindow in B: each channel within 2, on ≥99.9% of pixels.
  - `test_open_settings_and_graph_window_restyle`.
  - `test_saved_current_reads_as_flat`.
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement. List every restyle site in the report.
- [ ] **Step 4:** Run the full suite and the single-file test; expect them to pass.
- [ ] **Step 5: Commit** `Live look switching: apply_look restyles the running app, Glass on and off, no restart`.

### Task 3: Polish pass (Windows)

**Files:**
- `squigmatch/ui/main_window.py`: centre the tab bar row.
- `squigmatch/ui/style.py`: the tab bar with no Glass box, and strip corners.
- `squigmatch/ui/workspace.py`: the toolbar bar, Source/Target alignment, the per-side combo, and the ☆/Mine buttons.
- Tests: `tests/test_polish.py`.

**Interfaces:**
- The tab bar's horizontal centre equals the window's centre (±2 px) at 1720 and 1280 px widths.
- Glass draws no strip box behind the tab bar.
- The toolbar row lives in one `QFrame#toolbar`, a card-coloured bar with the panel radius. All its controls share one height (the combo height), and every child's vertical centre is within 1 px of the others.
- In Source and Target, the title row, the search row and the Load row each sit at the same y (±1 px).
- The per-side combo has the input frame and is hidden while it has no items.
- ☆/Mine are `tonalTool` pills.
- A Glass strip's radius equals its content's radius: a pill strip is a pill, and a text strip uses the chip radius.

- [ ] **Step 1: Write the failing tests.** Geometry tests for each item above, in Current/Flat and Glass, dark.
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Regenerate the goldens and refs, look at them, take real-font screenshots of the top of the IEMs and Headphones tabs (Flat dark/light, Glass dark), and describe them. Run the full suite; expect it to pass.
- [ ] **Step 5: Commit** `Windows polish: centred tab row, one toolbar bar, aligned source and target cards, matching corners`.

### Task 4: A hint of depth (Windows)

**Files:**
- `squigmatch/ui/widgets.py` (`Card` paints shadow and edge-light, `Switch` thumb shadow)
- `squigmatch/ui/style.py` (primary button sheen as a QSS `qlineargradient`, input top edge)
- the Glass panel painter in `glass_paint.py` (the same shadow and edge-light)
- tests: `tests/test_depth.py`

**Interfaces:** match the mockup's "A hint":
- **Card shadow:** an 18 px soft drop shadow, offset 6 px. Alpha 0.35 in dark and black, 0.10 in light.
- **Edge-light:** a 1 px top inner line. White at 0.05 in dark, 0.8 in light.
- **Primary sheen:** white at 0.22 in dark or 0.18 in light at the top, fading to 0 at 55%.
- **Inputs:** a top edge 1 px darker. Black at 0.45 in dark, 0.10 in light, blended.
- **Switch thumb:** a 1 px shadow at 0.35.

The shadow is cached per size and colour, so a card repainting under a drag doesn't recompute it. Text contrast is unchanged: the sheen doesn't pass under the label's contrast-critical area, or the test checks the label over the sheen's lightest point.

- [ ] **Step 1: Write the failing tests.** Render a card, a primary button, an input and a switch in dark and light, and sample the shadow, edge-light and sheen pixels. Check the primary button label is ≥4.5 over the sheen. Check the card's shadow is computed once across 50 repaints.
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Regenerate the refs and goldens, look at them, and run the full suite; expect it to pass.
- [ ] **Step 5: Commit** `A hint of depth: soft card shadows, top edge-light, button sheen, sunk inputs`.

### Task 5: Appearance gallery and Make your own (Windows)

**Files:**
- `squigmatch/ui/settings_window.py`: replace the Theme row, the Style row and the Themes… button with the gallery.
- `squigmatch/ui/appearance.py` (new): `AppearanceGallery`, `ThemeCard`, `MakeYourOwn`.
- `squigmatch/ui/theme_editor.py`: retire it. Keep any helpers the gallery reuses.
- `squigmatch/ui/ui_settings.py`.
- Tests: `tests/test_appearance.py`.

**Interfaces:**
- `AppearanceGallery(parent)` has a Material segmented control (Flat/Glass), a Mode segmented control (Dark/Black/Light) and a row of `ThemeCard`s in gallery order. Custom themes come after the presets, then a "Make your own" card.
- Any click calls `style.apply_look(...)` and saves at once.
- `ThemeCard(theme_id)` paints a thumbnail from that theme's palette in the current material and mode: a background, a card with two text bars, a primary pill and a tonal pill, plus the Glass wash when Glass is on. It shows the name and 1–4 dots, and repaints on `look_changed`.
- A card is hidden for a material and mode where `themes.readable(spec, material, mode)` is False. That function is pure and checks every text pair, including the Glass panel, strip and pill rules.
- `MakeYourOwn` has:
  - 20 curated seeds on a wheel
  - Feel: 4 steps, mapped per the spec's call 5
  - a name field
  - Save, which saves a custom theme only if it is readable in all six combinations
  - live application while editing, with Cancel restoring the previous look
  - an older custom theme keeps its extra fields, showing "Custom colour kept", until a wheel colour is picked

- [ ] **Step 1: Write the failing tests**
  - `test_gallery_order_and_dots`
  - `test_click_applies_live_and_saves`
  - `test_every_preset_readable_in_all_six`, which also asserts no preset card is hidden
  - `test_make_your_own_feel_mapping`
  - `test_old_custom_theme_keeps_fields`
  - `test_cancel_restores_look`
  - `test_restart_prompt_gone_for_appearance`
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Take real-font screenshots of Settings → Appearance in Flat dark, Flat light and Glass dark, and of Make your own. Run the full suite; expect it to pass.
- [ ] **Step 5: Commit** `Appearance gallery: Flat/Glass, Dark/Black/Light, themes subtle to colourful, guided Make your own, all live`.

### Task 6: Android parity

**Files:**
- `android/app/src/main/java/app/squigmatch/android/ui/SettingsScreen.kt`: show "Flat" for the old "Current"; replace the colour-theme chips with thumbnail cards in gallery order with dots, drawn in the chosen material and mode.
- `ui/theme/Glass.kt` / `Theme.kt`: the depth hint in Flat:
  - card shadow elevation 1–2 dp
  - filled-button sheen, as a vertical gradient overlay at the same alphas as Windows
  - text fields with a top edge 1 dp darker
- Tests: `GlassLogicTest` / a new `AppearanceTest`, for order, dots, Flat label mapping and the readable() parity of the gallery list.

- [ ] **Step 1: Write the failing tests.**
- [ ] **Step 2:** Run the tests; expect them to fail.
- [ ] **Step 3:** Implement. Android app code changes only for these items.
- [ ] **Step 4:** Run Android uncached, plus `assembleDebug`; expect them to pass.
- [ ] **Step 5: Commit** `Android: Flat label, theme cards in gallery order with colourfulness, a hint of depth`.

### Task 7: Check and hand-over (lead)

- [ ] Run the full Python suite, the single-file test, Android uncached with `lintVitalRelease`, then the exe build and its smoke test, then the APK build.
- [ ] Take screenshots for the user: the gallery in all six combinations, and every main tab in Flat and Glass, dark and light.
- [ ] CHANGELOG `[Unreleased]`:
  - **Changed:** "Appearance is now one live gallery: Flat or Glass, Dark, Black or Light, and themes from subtle to colourful, all applied instantly with no restart. Make your own picks a colour and how colourful it is. Every combination stays readable. A hint of depth on cards and buttons, and a polish pass on spacing, alignment and corners."
  - **Changed:** the theme names Graphite and Slate.
- [ ] Commit, then back up with `tools/backup_local.py --builds`.
