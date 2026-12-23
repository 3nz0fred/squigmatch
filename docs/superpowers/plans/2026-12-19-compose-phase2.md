# Compose transition — Phase 2: foundations and the shared design system

**Done** (9.2.0-beta.2). The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** fix the trial's open problems, which are DX12 memory growth, Android-only engine types, package names, icons and window chrome. Then
build the Reference design 2 design system as shared Compose components and put both apps on it.

**Spec:** `docs/superpowers/specs/2026-12-19-compose-transition-design.md`.

**Phase 1 ledger:** `.superpowers/sdd/2026-12-19-compose-phase1/progress.md`. It includes the final review's "phase 2 must include" list.

**Visual reference:** `.design/overhaul/reference-2/`, frozen: match, compare, device, editor and phone layouts, plus `themes.html` for the theme engine.

**Branch:** `compose-transition`. When the phase ends and every suite is green, it is merged into `beta`.

## Global constraints

- **Versions and setup:** Kotlin 2.4.21, Compose Multiplatform 1.12.2 and AGP 9.5.1. The targets are Android and `jvm("desktop")`, and commonMain may use JDK APIs.
- **Renderer:** the user chose **DirectX 12**, which is Skiko `DIRECT3D` (Direct3D 12). Don't switch the default renderer without asking the user.
- **Checks:** every task must pass the Android check (from `android/`:
  `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q --no-build-cache cleanTestDebugUnitTest testDebugUnitTest :shared:desktopTest :desktop:desktopTest assembleDebug`).
  - Fresh XML.
  - At least 387 Kotlin tests in total. Before phase 2 there were 341 in :app, 41 in :shared and 5 in :desktop.
- **Python:** if Python files change, `py -3.10 -m pytest` passes for the touched tests.
- **Git:**
  - Commit with `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`.
  - End messages with a blank line, then `Co-Authored-By: Claude <model> <noreply@anthropic.com>`.
  - Stage explicit paths. Use `git mv` for moves. Never push. Never send anything to a real device.
- **Look:** follow Reference design 2.
  - Lifted, stepped surfaces.
  - Controls that look pressable: a fill, a border and a hover. Filled slider tracks with round thumbs. Real switches. Boxed fields with an underline. A tinted selected segment. Disabled controls are clearly muted.
  - Sentence-case labels, with mono for numbers only.
  - Locked fields are dashed, with a lock icon and the tooltip "Set by <device>".
  - Glass is optional and has colour.
  - Every setting stays visible, with no submenus for settings.
- **Theme engine rules** (from `themes.html`):
  - Contrast: body and muted text at 4.5:1 or better, the signal on panels at 3:1 or better.
  - Light mode splits the signal: a brighter tone for fills and LEDs, a darker one for text and curves.
  - Neutral themes still get a signal colour; High contrast uses cyan and yellow.
  - Curve-colour collision: a hue within 28° of the signal switches to a fallback.
- **Android must stay behaviourally the same**, except where a task explicitly restyles it.

## Review focus

1. **Memory:** after the fix, RSS over 20 fits on DX12 stays roughly flat, within about 10%, after the warm-up.
2. **The package move breaks reflection:** check for Chaquopy or Python code that names Kotlin classes by string, and for any `jclass(...)` in `squigmatch_mobile/`.
3. **Contrast:** the components must pass the legibility rules in every theme × mode. Test the rules themselves.
4. **Hit targets:** at least 32 dp on desktop and 48 dp on phone. Keyboard focus is visible on desktop.
5. **Window chrome:** the custom title bar must keep Windows snap layouts, double-click to maximise, drag to move, resizing from the edges, and min/max/close.

---

### Task 1: DX12 memory growth: find and fix
- Reproduce it with `-Dsquigmatch.demo=true -Dsquigmatch.fits=20`: RSS and NMT after each fit.
- **Bisect** by turning parts off one at a time:
  - the live fit preview (no redraws during the fit);
  - ResponseChart (a blank box in its place);
  - the text and region labels;
  - the glass and wash background.
- Check our own code for GPU resources made fresh on every frame:
  - new `Path` or `Shader` objects, or `Paint` with shaders, created in `DrawScope` each frame;
  - `graphicsLayer` or `drawWithCache` misuse;
  - `ImageBitmap`s created during a fit.
- Check Skia's GPU resource cache limit. If Skiko exposes a setting, cap it.
- **Pass mark:** RSS within about 10% across fits 5–20 on DX12. Report before and after, with the cause.
- If the leak is inside Skiko itself, stop and report. The lead will ask the user.

### Task 2: package rename and the remaining engine types
- **Rename** every package in `:shared` from `app.squigmatch.android.*` to `app.squigmatch.shared.*`, as a mechanical move with imports updated in `:app` and `:desktop`. Keep `:app`'s own classes in `app.squigmatch.android.*`.
  - Grep `squigmatch_mobile/` and `android/app/` for class names in strings (Chaquopy `jclass`, reflection) and update them.
  - If something blocks the rename, stop and report.
- **Move** the remaining data types and parsers that `:app` keeps only for typing into `:shared`, and promote their methods from `EngineAndroid.kt` onto the shared `Engine`:
  - browse;
  - all `cmp*` calls and `rigConverter*`;
  - presetsList, presetsSave, presetsDuplicate and presetsImportText;
  - online*;
  - hwPlan, hwKnown, hwDacLabels and hwCatalogue*;
  - updateExpectedSha256, using `java.util.Base64`.
  Only the `hw*` calls that take a live transport stay in `:app`.
- Re-create the deleted `@Preview`s (ResponseChart and ChartLegend) in `:app`'s debug source set.

### Task 3: icons and fonts
- Add the JetBrains multiplatform `compose.materialIconsExtended` to `:shared`. It is the same Material Icons Rounded set Android uses today, so swap Android's dependency for it and drop the AndroidX icons artifact if nothing else needs it.
- Use real icons on desktop in place of task 4's Unicode glyphs.
- **Fonts on desktop:** Segoe UI Variable Text for the UI and Cascadia Mono for numbers, with fallbacks. Bundle nothing yet, but document the fallback.

### Task 4: theme engine and the Reference design 2 components in `:shared`
- **Split** Theme.kt and Glass.kt so their pure parts move to `:shared` (`schemeFor`, `glassPanelAlpha` and the like). StyleSpecTest and DefaultSchemeExportTest move to `:shared` tests with them.
- **Tokens:** add Reference design 2 tokens derived from the roles, following `themes.html`'s `tokens()` (the hybrid mapping in `reference-2/match.html`):
  bg, s1, s2, s3, line, line2, line3, track, thumb, ac, onac, achover, acs, onacs, actx, ok, warn, bad, glassfill and glassline.
  Add the rules: contrast checks, the light-mode signal split, signal colours for neutral and high-contrast themes, and the curve collision fallback. **Unit-test every rule across all presets × Dark/Black/Light.**
- **Components** in `:shared`, matching Reference design 2: `SmButton` (primary, tonal and plain; disabled), `SmSegmented`, `SmSwitch`,
  `SmField` (number field with a unit; locked state), `SmSlider` (filled track, round thumb, ticks), `SmKnob`, `SmChip`, `SmPane` (flat or glass) and
  `SmStepHeader`.
  - Desktop sizing: 30–32 dp controls. Phone sizing: 48 dp targets. Choose by window-size class.
  - Hover, pressed, focus and disabled states.
  - Use Haze for glass, since it is multiplatform.
- Add a desktop gallery screen that shows every component in every state. Render it to PNGs in Dark, Light and Glass.

### Task 5: desktop window chrome
- **Window:** an undecorated window with a custom title bar holding the brand, the tab strip (IEMs, Headphones, Compare, EQ editor, Device EQ, Presets; only IEMs is active in phase 2), the search box, a device chip, settings and min/max/close.
- **Native behaviour must be kept:** snap layouts (handle `WM_NCHITTEST` for HTCAPTION, the edges and HTMAXBUTTON), double-click to maximise, edge resizing, and DPI changes.
- **Mica:** try ComposeWindowStyler with Mica. If it can't co-exist with the custom chrome, use the coloured wash and report why.

### Task 6: desktop Match on the design system
- Rebuild the trial Match screen from the task 4 components, inside the task 5 chrome.
- Move `MatchModel` to a shared, plain `ViewModel` (lifecycle-viewmodel multiplatform), with typed side enums and memoised chart data.
- Keep everything the trial already does working, and add the reference's missing pieces that need no new engine work: browse, stack and the target-curve segment, using the task 2 methods.

### Task 7: Android on the design system (visual refresh, phase 2 scope)
- Restyle Android's Match screen and Fit card to the shared components and tokens, using the phone layout in `reference-2/phone.html`.
- Behaviour stays the same; only the look changes.
- **Screenshots:** Robolectric isn't available, so use a Compose desktop render of the shared phone layout. Describe what was checked on a device, or say that it wasn't.
