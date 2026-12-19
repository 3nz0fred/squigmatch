# Compose Multiplatform transition: design

Date: 2026-12-19.

**Status:** the user approved the direction, in these words: "lets execute everything and start the transition". Phase 1 is the agreed trial; later
phases go ahead phase by phase, each after a review.

## Intent

**The problem:** the Windows app (PyQt6 widgets) feels rough next to the Android app (Jetpack Compose). Today, every feature is built twice.

**The decision:** replace the Windows UI with **Compose Multiplatform**, sharing the Android app's Compose code. That gives one UI codebase for
Windows and Android, which keeps them at parity by construction. It also opens a path to macOS and Linux later.

**The look:** Reference design 1 (`.design/overhaul/reference-1/`, frozen) and **Reference design 2** (`.design/overhaul/reference-2/`, frozen:
Match, Compare + Find similar, Device EQ, EQ editor, phone layout, theme engine).

## Goals

- Every feature of today's Windows app and Android app exists in the new UI. Nothing is lost.
- **Matching comes first.** Every setting stays visible, with no submenus for settings. Controls look pressable. Dark surfaces are lifted and stepped.
  Glass is optional and has colour.
- **One theme engine:** the existing shared generator (`squigmatch/data/themes.json`, `themes.py` / `TonalPalette.kt`) plus the
  Reference design 2 tokens and rules (legibility at 4.5:1, the light-mode signal split, curve-colour collision rules).
- **Windows feels native:** a Mica window backdrop, Segoe UI Variable text, and native window controls.
- **The engine stays one Python package**, behind the JSON API it already has (`squigmatch_mobile/bridge.py`, documented in
  `android/ENGINE_API.md`). A future Rust core can answer the same calls, so the UI never has to change for it.

## Non-goals and anti-goals

- No web UI (no Tauri, no Electron). No iOS iconography. Not the "military" Instrument look. No generic AI-dashboard styling.
- The Qt app is not removed until the new Windows app matches it feature for feature. Both ship side by side until then.
- No change to the engine's maths, the device protocols or the data formats as part of the UI move.

## Architecture

### The Gradle project, in `android/`

| Module | What it is |
|---|---|
| `:app` | The Android application, as today: Chaquopy, Activity, USB/BLE transports. It depends on `:shared`. |
| `:shared` | **New.** A Kotlin Multiplatform module using AGP 9's `com.android.kotlin.multiplatform.library` and Compose Multiplatform. It has `commonMain` (screens, theme, charts, view models, models), `androidMain` and `desktopMain` (a JVM target). |
| `:desktop` | **New.** A Compose for Desktop application, depending on `:shared`. It holds the window, Mica and the Python worker. |

**Versions:** Kotlin 2.4.21 stays. Compose Multiplatform is 1.12.2 (the release paired with Kotlin 2.4.21). AGP 9.5.1 stays. Haze 2.2 is already
multiplatform, so it provides the glass. material-icons-extended is not part of Compose Multiplatform by default: either use the JetBrains
multiplatform icons artifact, or ship the few dozen icons used as vector resources. The phase 1 audit counts them.

### The engine boundary

- **One interface in `commonMain`:** `EngineBridge`, with `suspend fun call(fn: String, args: List<JsonElement>): String`. Each call is the name of a
  bridge.py function plus JSON arguments, and returns JSON text. The typed `Engine` wrapper that already exists (`Engine.kt`) moves onto this interface.
- **Android:** the Chaquopy implementation, as today.
- **Desktop:** `squigmatch_mobile/sidecar.py`, a new file. It is a small Python process that reads one JSON request per line from stdin
  (`{"id", "fn", "args"}`), calls `bridge.<fn>(*args)` and writes `{"id", "ok", "result" | "error"}`.
  - The Kotlin side runs calls one at a time, as Android does today.
  - If the process dies, the Kotlin side restarts it and replays `start()` and the last state.
  - Long calls (fit, index load) use the existing progress polling functions.
  - When developing, the worker runs `py -3.10 -m squigmatch_mobile.sidecar`. When shipped, it runs a PyInstaller-built `squigmatch-engine.exe` bundled with the app.
- **Desktop-only engine features stay in Python, behind the worker:**
  - Device EQ over USB HID and Bluetooth (`squigmatch.hwpeq` service, hidapi, bleak/winrt).
  - Equalizer APO push and per-output config.
  - A/B audio (sounddevice).
  - Updates.
  - Each gets bridge-style functions (new `desktop_*` functions where Android has no equivalent).

### Layouts

The same screens and components serve both platforms. A window-size class picks the layout:
- **Wide (desktop):** Reference design 2's three columns, with the match area across the top.
- **Compact (phone):** Reference design 2's phone layout, with a bottom bar and the glass action bar.

## Phases

Each phase is planned task by task, built by cheap workers (Haiku for mechanical tasks, Sonnet for integration), reviewed by Opus after every task,
and given a whole-phase Opus review. Antigravity reviews the result afterwards. Each phase ends merged into `beta` with every test suite green.

0. **Verify the current beta.** The Fit EQ live-device and device-lock work needs its single-file and Android test runs, then hardware checks.
1. **Scaffolding and desktop trial** (the go/no-go):
   - Add the `:shared` and `:desktop` modules, with Android still building and its tests passing.
   - Move theme, tonal palette, glass and ResponseChart into `commonMain`.
   - Build the sidecar and `EngineBridge`.
   - The trial is a desktop window with Mica showing the Match screen in the Reference design 2 layout, driven by the real engine: load the index,
     search, load source and target, fit, and draw the curves.
   - **Go/no-go checks:** cold start time, smooth resizing and dragging, memory, the installer size estimate (JVM plus sidecar), and whether the
     sidecar survives sleep and resume.
2. **Shared design system:** the Reference design 2 components (buttons, segments, switches, fields, sliders, knobs, panes, glass) and the
   theme tokens and rules, in `commonMain`, with tests for the legibility and collision rules. Android moves onto them (its visual refresh).
3. **Match (IEM and Headphone)**, with full feature parity with the Qt workspace and the Android Match screen, on desktop and phone.
4. **Compare + Find similar.** `find_similar` becomes a shared engine function: ranking, then a fit for each of the top N. It is used by both UIs.
5. **EQ editor**, at parity, including knobs, faders, table, colour schemes and import/export.
6. **Device EQ:** desktop through the sidecar's Python transports; Android keeps its Kotlin transports.
7. **Presets, Settings, Appearance, updates, APO, A/B audio** and everything else left.
8. **Packaging and switch-over:**
   - jpackage or the existing installer, plus the bundled sidecar; signed updates (never regenerate the keys); CI.
   - The Compose app becomes the Windows app.
   - The Qt UI is retired once parity is signed off. The one-file `SquigMatch.py` GUI goes with it; the CLI stays.

## Decisions made on the user's behalf (the user can change them)

- **Branch:** the work happens on a `compose-transition` branch, merged into `beta` at the end of each phase. A long restructure would otherwise block small beta fixes.
- **Bundling:** the desktop engine runs as a separate Python process rather than an embedded interpreter. That is simpler and more robust, and it matches the Rust-later plan.
- **Retiring the single-file GUI:** the one-file `SquigMatch.py` GUI is retired in phase 8, since it cannot carry a JVM UI. This needs the user's sign-off at phase 8.

## What's left to the builder

- The exact module wiring and version catalogue entries.
- How the sidecar frames messages and handles errors, within the contract above.
- Which Android files move in which order. The phase 1 audit decides this.
