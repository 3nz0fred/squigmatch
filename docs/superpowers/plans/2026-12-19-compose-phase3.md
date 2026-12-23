# Compose transition — Phase 3: Match parity on both platforms

**Done** (9.2.0-beta.2). The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** one shared Match implementation (the view model plus screens) runs the IEM and Headphones tabs on both Android and Windows, with every
Match feature that either app has today.

**Out of scope here:**
- Equalizer APO push, Send to device and A/B audio. These stay disabled placeholders on desktop and keep working on Android through the existing code paths, until phases 6 and 7.

**Spec:** `docs/superpowers/specs/2026-12-19-compose-transition-design.md`.

**Previous ledgers:** `.superpowers/sdd/2026-12-19-compose-phase{1,2}/progress.md`. Phase 2's final review lists what phase 3 must include.

**Visual reference:** `.design/overhaul/reference-2/match.html` (desktop) and `phone.html` (phone).

**Branch:** `compose-transition`. When the phase ends and every suite is green, it is merged into `beta`.

## Global constraints

- **Versions and setup:** Kotlin 2.4.21, CMP 1.12.2, AGP 9.5.1. Shared code is `app.squigmatch.shared.*`, :app is `app.squigmatch.android.*`, :desktop is `app.squigmatch.desktop.*`. commonMain may use JDK APIs.
- **Renderer:** DirectX 12, with the GPU cache capped at 64 MB. Desktop Glass is tint-only with Mica Alt behind it. Android keeps Haze.
- **Checks:** each task must pass, from `android/`:
  `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q --no-build-cache cleanTestDebugUnitTest testDebugUnitTest :shared:desktopTest :desktop:desktopTest assembleDebug`
  - Fresh XML.
  - At least 439 Kotlin tests in total, 337/76/26 today. Tests may move between modules, but none may be lost.
- **Python:** if Python changes, run `py -3.10 -m pytest -q -p no:cacheprovider` on the touched tests plus `tests/test_sidecar.py tests/test_bridge.py`.
- **Git:**
  - Commit with `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`.
  - End messages with a blank line, then `Co-Authored-By: Claude <model> <noreply@anthropic.com>`.
  - Stage explicit paths. Use `git mv`. Never push.
- **Safety:** never send anything to a real device. **Stop only processes you started, by PID; never kill by name.**
- **Look:** Reference design 2.
  - Every setting visible, with no submenus for settings. Controls that look pressable. Sentence case. Mono for numbers only.
  - Contrast at 4.5:1 or better for text, including over Mica and glass.
  - Hit targets of 32 dp or more on desktop and 48 dp or more on phone.
- **Android parity is the rule:** no Android Match feature may be lost, and every move is checked against a before/after feature map.

## Review focus

1. **Android features lost in the switch to the shared view model.** These must all still work:
   - favourites and Mine;
   - import a measurement file;
   - variants, stacking and every-reviewer stacking;
   - target curves;
   - preferences;
   - profiles and start-up defaults;
   - connected device and the device lock;
   - the placebo hint and Next steps;
   - export;
   - handing off to Compare and the Editor;
   - A/B.
2. **Settings persistence:** values saved by today's Android app (SharedPreferences keys) must still load after the switch.
3. **Restart and replay:** the desktop sidecar replays only steps that succeeded. Android, where Chaquopy has no restart, must not run replay code paths at all.
4. **Off the UI thread:** every engine call stays off the UI thread on both platforms, with no blocking on the main thread or the EDT.
5. **Real screens in render tests:** render tests must use the real screen composables with a fake engine, not stand-ins.

---

### Task 1: platform services in `:shared`
- **Interfaces in commonMain:**
  - `SettingsStore` (typed get/put, keyed);
  - `FilePicker` (open text and binary, save text);
  - `Clipboard`;
  - `Sharer`;
  - `UrlOpener`.
  Provide them through a `PlatformServices` holder or CompositionLocal.
- **Android implementations** wrap today's code: SharedPreferences with **the same keys and file names** (`squigmatch_settings` and the rest), activity-result launchers, ClipboardManager and Intents.
- **Desktop implementations:**
  - a JSON settings file in the desktop home dir;
  - AWT `FileDialog` (Windows-native) on the EDT, kept off the UI coroutine;
  - the AWT clipboard;
  - "share" becomes copy, plus a tooltip;
  - `Desktop.browse` for URLs.
- **Tests:** a round-trip test for each desktop implementation. For Android, use a fake-backed test that the key names are unchanged.

### Task 2: MatchViewModel parity
- Port every Match feature that `MainViewModel` (and its helpers in `:app`) has but `MatchViewModel` lacks into the shared `MatchViewModel`, using the task 1 services:
  - favourites and Mine;
  - import file;
  - variants;
  - stack add, remove, clear and all;
  - target curves;
  - preferences, smoothing, agreement, rig comp and norm mode;
  - limits;
  - max out;
  - layer prefs;
  - profiles (save, load, delete) and start-up defaults;
  - the connected device and device lock state (from the bridge's `set_connected_device` state fields);
  - the placebo hint;
  - Next steps;
  - export text (APO, ParametricEQ, Wavelet, Wavelet clone) through the FilePicker and Clipboard;
  - the hand-off requests to Compare and the Editor, as events.
- **Kind:** one view model per kind (iem or hp).
- **Restart replay:** only on desktop (an injected policy). Android passes a no-op.
- **Tests:** port `MainViewModel`'s logic tests and FitLogic/FlowLogic/MatchPageLogic coverage to `:shared` tests, using a fake EngineBridge.

### Task 3: Android on MatchViewModel
- Android's Match tab and its IEM and Headphone sub-tabs use the shared `MatchViewModel` and the shared screen composables, with phone density and Haze glass.
- `MainViewModel` keeps only what other tabs need. Everything else is removed, and nothing is lost.
- **Feature map:** a before/after map of every Match feature and where it lives now. Review focus 1 and 2 are the acceptance bar.
- **Render tests:** they use the **real** shared Match screen composables with a fake engine at 390×844, in Dark+Glass, Light+Flat and Black. PNGs go in `.design/overhaul/phase3/`, and someone looks at them.

### Task 4: desktop Match parity and Headphones
- Desktop uses the same shared screens at desktop density.
- Fill the gaps from task 6 of phase 2:
  - Library: saved lists and favourites;
  - Load converter (the rig converter import, behind the existing acknowledgement);
  - Import file;
  - the brand filter in Browse;
  - Export to file and clipboard;
  - profiles;
  - the device chip, showing "No device" until phase 6 (with no discovery yet).
- **Headphones:** enable the Headphones tab (kind `hp`).
- **Placeholders:** APO push, Send and Listen stay disabled with the tooltip "Phase 7".
- **Screenshots:** of the real window, in `.design/overhaul/phase3/`.

### Task 5: Android visual completion for the Match tab
- Restyle the Material pieces still left on the Match tab onto the Sm components: the Browse screen, the curve sheets, dialogs, ExportActions, and the profile and settings pieces opened from Match.
- Restyle the bottom navigation bar to match `phone.html`. Decide how the seam with the other, still-Material tabs is handled: apply the Sm tokens app-wide to Material colour roles as a bridge. Report the decision.

### Task 6: memory drift
- Desktop working set grows about 0.5 MB per fit after fit 20, plus a step between fits 10 and 20.
- Find out whether it's Java heap (`jcmd GC.class_histogram` diffs between fit 20 and fit 40) or native (NMT diffs).
- Fix it if it's ours. Report it if it's Skiko or the driver.
- **Pass mark:** within 5% from fit 20 to fit 60.
