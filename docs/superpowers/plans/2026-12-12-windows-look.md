# Windows Look Implementation Plan

**Done:** released in 9.1.0. The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every Windows colour comes from Android's Material roles. Windows uses Android's defaults, one set of shapes and text sizes, and controls that match Android.

**Architecture:** Android writes out its fully resolved default schemes and chart colours to `squigmatch/data/default_scheme.json`. One Python mapper turns a role set, from that file or from `themes.generate_roles`, into the `style.py` palette. Every widget then reads palette keys that name roles: no iOS colour keys and no hex literals. Shape and type tokens in `style.py` feed every style sheet and painter.

**Tech Stack:** Python 3.10, PyQt6 and Qt style sheets, pyqtgraph; Kotlin JVM unit test (Android test only).

**Spec:** `docs/superpowers/specs/2026-12-12-windows-look-design.md` (read its "Calls made after the builder check").

## Global Constraints

- Branch `beta`. Commit with `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`, ending the message with a blank line then `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Never push.
- Only paint and style sheets change. No behaviour, layout structure, setting or feature changes.
- Android app code does not change. Android tests and fixtures may.
- Every colour comes from roles through one mapper. Role names are Material's camelCase names, as `themes.generate_roles` returns them.
- Contrast is at least 4.5:1 for text and icons, and at least 3:1 for headings of 18 px or more and for non-text marks (switch tracks, slider tracks, focus rings). This holds for every built-in and preset theme, in light and dark.
- The Glass contract in `squigmatch/data/styles.json` does not change. When a palette changes, regenerate `tests/data/glass_vectors.json` deliberately (`GLASS_WRITE_VECTORS=1`). The Kotlin `glassMathMatchesSharedVectors` must still pass.
- A task that changes Current painting or the QSS regenerates two things on purpose and says so in its report: the Current pixel references (`tests/data/glass_current/`, `GLASS_WRITE_REFS=1`) and the QSS goldens (`tests/data/qss_current_{dark,black,light}.txt`). Look at the regenerated images before committing.
- Python tests: `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q -p no:cacheprovider tests`. Android, from `android/`: `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q testDebugUnitTest`. Count Android tests from the result XMLs.
- Screenshots for checking need real fonts: `QT_QPA_FONTDIR=C:/Windows/Fonts`.

## Review Focus

1. A custom theme saved by an older version, including one with its own light or dark mode, still loads and produces a palette with every key, new keys included.
2. Disabled states (buttons, switches, segments, sliders) stay visibly disabled and readable at 3:1 on every theme.
3. With Glass on, panels, strips and status pills still meet their rules with the new colours. The vectors regenerate and pass in Python and Kotlin.
4. The extreme presets (high-contrast, mono, a light-mode custom theme) keep every text pair readable.
5. A user's saved graph colours still win over the new default curve colours. Users with none get Android's ChartColors.

---

### Task 1: Shared default scheme file

**Files:**
- Create: `android/app/src/test/java/app/squigmatch/android/ui/DefaultSchemeExportTest.kt`
- Create: `squigmatch/data/default_scheme.json` (written by that test)
- Modify: `squigmatch/ui/themes.py` (loader)
- Test: `tests/test_default_scheme.py`

**Interfaces:**
- Produces: `default_scheme.json` = `{"schema": 1, "roles": {"dark": {...}, "light": {...}, "black": {...}}, "chart": {"dark": {"target","source","post","eq","error"}, "light": {...}}, "_doc": "..."}`. Every role set has the same keys as `themes.generate_roles(...)`. Colours are `#RRGGBB` upper-case.
- Produces: `themes.default_roles(family: str) -> dict[str, str]`, where family is `"dark"`, `"black"` or `"light"`, and `themes.default_chart(light: bool) -> dict[str, str]`. Both read through `data_files.read_text("default_scheme.json")`.

- [ ] **Step 1: Write the failing tests**
  - Kotlin `defaultSchemeFileMatchesTheApp`: it builds the scheme the app uses for a null spec (`schemeFor`, or whatever `Theme.kt` exposes) in light, in dark, and in dark with true black, plus `ChartColors` light and dark. It compares each role, and each chart colour, with `File("../../squigmatch/data/default_scheme.json")`. With `SQUIGMATCH_WRITE_DEFAULT_SCHEME=1` it writes the file instead.
  - Python `test_roles_have_every_key`: `set(default_roles(f)) == set(generate_roles({"seed": "#415F91"}, True))` for each family.
  - Python `test_chart_has_five_curves`.
- [ ] **Step 2:** Run both; expected: fail (no file, no loader).
- [ ] **Step 3:** Write the Kotlin export and run it once with the env var to write the file. Then add the Python loaders.
- [ ] **Step 4:** Run both; expected: pass. Kotlin passes without the env var.
- [ ] **Step 5:** Commit: `Shared default scheme: Android's resolved Dark/Light/Black and chart colours in squigmatch/data`.

### Task 2: Role-backed palettes

**Files:**
- Modify: `squigmatch/ui/themes.py` (`to_windows_palette` → one shared mapper)
- Modify: `squigmatch/ui/style.py` (built-ins from roles, new keys, curve colours)
- Modify: every reader of the old `ERROR` curve key (at base `ui_settings.default_graph_colours`, plus any `style.ERROR` used for the error curve) → `CURVE_ERROR`
- Regenerate: the Glass vectors, the Current refs and the QSS goldens
- Test: `tests/test_role_palette.py`

**Interfaces:**
- Consumes: `themes.default_roles`, `themes.default_chart` (Task 1).
- Produces: `themes.roles_to_palette(roles: dict, family: str, chart: dict) -> dict`. It covers every key in the spec's Phase 1 mapping, plus the new keys `PRIMARY_CONTAINER`, `ON_PRIMARY_CONTAINER`, `SECONDARY_CONTAINER`, `ON_SECONDARY_CONTAINER`, `TERTIARY`, `TERTIARY_CONTAINER`, `ON_TERTIARY_CONTAINER`, `ERROR`, `ERROR_CONTAINER`, `ON_ERROR_CONTAINER` and `OUTLINE`, and `SOURCE/TARGET/POST/EQ` from `chart`, with the `ERROR` curve renamed `CURVE_ERROR`. `style.PALETTES["dark"|"black"|"light"]` = `roles_to_palette(default_roles(f), f, default_chart(f == "light"))`. Generated themes use the same mapper with `generate_roles` and the family's chart.
- The old keys `GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO` stay for now as aliases: GREEN→PRIMARY, ORANGE→TERTIARY, YELLOW→TERTIARY, RED→ERROR, PINK/PURPLE/TEAL/INDIGO→TERTIARY. That keeps the app running until Task 3.

- [ ] **Step 1: Write the failing tests**
  - `test_builtins_equal_android`: `palette("dark")["BG"] == default_roles("dark")["surface"]`, and the same for every mapped key, in each family.
  - `test_curves_follow_chart`.
  - `test_every_palette_has_every_key`: built-ins, every preset in both families, and a saved custom spec with `"mode": "light"`.
  - `test_text_pairs_readable`: for every palette above, each of these pairs is ≥4.5:
    - TEXT on BG, CARD and FILL
    - TEXT_2 on BG and CARD
    - ON_ACCENT on ACCENT
    - SEGMENT_ON_TEXT on SEGMENT_ON
    - ON_SECONDARY_CONTAINER on SECONDARY_CONTAINER
    - ON_TERTIARY_CONTAINER on TERTIARY_CONTAINER
    - ON_ERROR_CONTAINER on ERROR_CONTAINER
    - ERROR on CARD
- [ ] **Step 2:** Run; expected: fail.
- [ ] **Step 3:** Implement. FILL_PRESSED and ACCENT_HOVER stay mixed as now; INK stays as now.
- [ ] **Step 4:** Regenerate the vectors, refs and goldens, and look at the images. Then run the full suite; expected: pass. Run Android `glassMathMatchesSharedVectors`; expected: pass.
- [ ] **Step 5:** Commit: `Windows palettes from Material roles: Android's defaults, one mapper for every theme`.

### Task 3: Semantic colours move to roles

**Files:**
- Modify: every current use of `GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO` in `squigmatch/ui/*.py`. At base they are in compare_refs.py:68, compare_tab.py:241,263, device_tab.py:147,214,215,344,387,1290, eq_editor.py:259, fit_dialog.py:160,163, preset_window.py:100,110,117,478, style.py:138-140,179-181,190,191,202,203,327, widgets.py:131,154 and workspace.py:898,899,1573,1613,1721.
- Modify: `squigmatch/ui/style.py` (remove the aliases)
- Test: `tests/test_no_literal_colours.py`

**Interfaces:**
- Rules by meaning:
  - "on", active and success → PRIMARY (switch on, Mine, connected, a fit that fits)
  - warning and placebo → TERTIARY, or TERTIARY_CONTAINER/ON_TERTIARY_CONTAINER for filled pills
  - error, danger and stop → ERROR, or ERROR_CONTAINER/ON_ERROR_CONTAINER for filled pills
  - star → TERTIARY
  - a quality scale (good / fair / poor) → PRIMARY / TERTIARY / ERROR
  - the EQ curve in the editor → the EQ curve colour
  - device slot colours (device_tab.py:147) → the five curve colours plus PRIMARY
  - the status-pill colours in style.py:327 → [TERTIARY, ERROR]
- The report has a table of every site → its new key.

- [ ] **Step 1: Write the failing test.** `test_no_literal_colours` scans `squigmatch/ui/*.py` except `style.py` and `themes.py`. It fails on any `#[0-9A-Fa-f]{6}` literal outside a short allow-list (each entry has a reason) and on any read of the eight old keys. It also checks the eight old keys are gone from `palette("dark")`.
- [ ] **Step 2:** Run; expected: fail with the site list.
- [ ] **Step 3:** Move each site and remove the aliases.
- [ ] **Step 4:** Regenerate the vectors (the pill colours changed), refs and goldens, and look at them. Run the full suite; expected: pass.
- [ ] **Step 5:** Commit: `Every Windows colour by its meaning: switches primary, warnings tertiary, errors error; iOS colours gone`.

**Checkpoint (lead):** screenshots of every tab, Windows next to Android, Dark and Light, Current and Glass, go to the user. Their answer may change Tasks 4-6.

### Task 4: Shape and type tokens

**Files:**
- Modify: `squigmatch/ui/style.py` (tokens, QSS), `graph.py`, `compare_graph.py`, `eq_editor.py`, `fit_dialog.py`, `device_tab.py` (fonts, radii)
- Regenerate: refs, goldens
- Test: `tests/test_style_tokens.py`

**Interfaces:**
- Produces, in `style.py`:
  - `RADIUS = {"panel": 20, "menu": 12, "input": 12, "chip": 8}`
  - pill buttons with a radius equal to half each button class's fixed height
  - `TYPE = {"heading": (22, 600), "title": (16, 600), "body": (13, 400), "label": (12, 500), "caption": (11, 400)}`
  - `font(role: str) -> QFont`, which returns `FONT` (falling back to `Segoe UI`) at that size and weight
- Glass panels keep `radius_px` from styles.json.

- [ ] **Step 1: Write the failing tests**
  - `test_qss_radii_are_tokens`: every `border-radius: Npx` in the Current and Glass QSS for each family is a token value, or a pill radius declared next to its class's height.
  - `test_plot_fonts_use_the_app_font`: the tick and label fonts of the main graph, the EQ editor graph and the compare graph have family `FONT` or its fallback.
- [ ] **Step 2:** Run; expected: fail.
- [ ] **Step 3:** Implement. Replace the 11 radii at base (2, 3, 5, 6, 7, 8, 9, 10, 13, 14, 17 px) and the scattered font sizes with tokens.
- [ ] **Step 4:** Regenerate the refs and goldens, look at them, and run the full suite; expected: pass.
- [ ] **Step 5:** Commit: `One set of corners and text sizes on Windows; graphs use the app font`.

### Task 5: Button and tab hierarchy

**Files:**
- Modify: `squigmatch/ui/style.py` (Current and Glass QSS), `widgets.py` (`Segmented`: a tick on the selected segment)
- Regenerate: refs, goldens
- Test: extend `tests/test_style_tokens.py`

**Interfaces:**
- `QPushButton` (default): SECONDARY_CONTAINER fill, ON_SECONDARY_CONTAINER text.
- `#primary`, `#start`: ACCENT fill, ON_ACCENT text.
- `#tinted`: PRIMARY_CONTAINER fill, ON_PRIMARY_CONTAINER text.
- `#plain`: text only, ACCENT text.
- `#stop`: ERROR_CONTAINER fill, ON_ERROR_CONTAINER text.
- `#chip`: OUTLINE border; when checked, SECONDARY_CONTAINER.
- `#segment` and `Segmented`: SEGMENT_ON when checked, with a "✓ " drawn before the label of the checked one.
- `QTabBar::tab:selected`: a SECONDARY_CONTAINER pill.
- Hover: a mix of the fill with its text colour at 0.08. Pressed: at 0.12. Disabled: TEXT at 0.38 on TEXT at 0.12, as Material does.

- [ ] **Step 1: Write the failing test.** `test_button_roles` parses the Current QSS for dark and light and checks the fill and text colour of each selector above. `test_disabled_readable_at_3`.
- [ ] **Step 2:** Run; expected: fail.
- [ ] **Step 3:** Implement in both QSS paths.
- [ ] **Step 4:** Regenerate the refs and goldens, look at them, and run the full suite; expected: pass.
- [ ] **Step 5:** Commit: `Windows buttons and tabs follow Android's hierarchy: filled, tonal, outlined, text`.

### Task 6: Control painters

**Files:**
- Modify: `squigmatch/ui/widgets.py` (`Switch`, `GrabSlider`, checkbox indicator QSS in `style.py`) and `eq_editor.py` (`Knob`, `Badge`, the preamp, the EQ ball selection ring), in both the Current and Glass paths
- Regenerate: refs
- Test: `tests/test_control_roles.py`

**Interfaces:**
- Switch on: ACCENT track, ON_ACCENT thumb. Switch off: FILL_HOVER track with an OUTLINE border, OUTLINE thumb. Disabled at Material's 0.38.
- Checkbox checked: ACCENT box with an ON_ACCENT tick.
- Slider: ACCENT active track, SECONDARY_CONTAINER inactive track, ACCENT thumb.
- Knob and preamp arc: ACCENT on a SECONDARY_CONTAINER track.
- EQ balls keep the band colour schemes; the selection ring is ACCENT.
- Glass painters read the same keys. The Glass alphas in styles.json stay.

- [ ] **Step 1: Write the failing tests.** Render each control (on, off, disabled) offscreen in dark and light, and sample the track, thumb and arc pixels against the expected keys, as `tests/test_glass_widgets.py` samples.
- [ ] **Step 2:** Run; expected: fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Regenerate the refs, look at them, and run the full suite; expected: pass.
- [ ] **Step 5:** Commit: `Windows switches, sliders, knobs and checkboxes in Android's shapes and roles`.

### Task 7: Check and hand-over (lead)

- [ ] Full Python and Android tests, then `packaging/build.py` and `packaging/smoke_test.py dist`, then `packaging/test_single_file.py`.
- [ ] Screenshots of every tab and window, Dark/Black/Light × Current/Glass, plus two presets, next to Android, for the user.
- [ ] CHANGELOG `[Unreleased]` → Changed: "Windows: the app now uses the same colours, shapes and text sizes as Android — Android's default palette, one colour system for every theme (switches, warnings and errors follow the theme), pill buttons and matching corners. Saved custom themes and graph colours keep working."
- [ ] Commit, then the backup routine (`tools/backup_local.py --builds`).
