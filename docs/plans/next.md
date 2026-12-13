# Work in progress (hand-off notes)

Last updated: 2026-12-08. `origin` = 3nz0fred/squigmatch. Branch: `beta` (last published: 9.1.0-beta.7). `main` = 9.0.5 (Latest).

## Done and released in 9.1.0-beta.1
- Android redesign: four (now five) bottom tabs, numbered Match steps, Next steps, the "What to write" source on Device.
- Android parity: import a measurement file, manual stacking, library browser, editor Import file, A/B listening.
- Windows: Send to DAC from the preset library.
- Compare on both platforms (plan: `docs/plans/squig-compare.md`).

## Feedback round 2 (user, 2026-12-05): all four parts merged and released in 9.1.0-beta.3
The merged beta passes 700 Python tests (71 skipped), the Android unit tests and debug build, and the Windows exe smoke test.
Each item needs Windows/Android parity unless it is Android-only by nature.

1. **Match flow** (DONE, merged 7b50178; only "2 Fit · More options" in the sticky header is missing):
   - move the target curve from Fit into "What you want";
   - sticky step/subsection headers that scroll in smoothly;
   - a tiny live graph next to the Settings gear, which jumps to the result;
   - a normal-size Fit EQ / Stop bar;
   - export formats (Wavelet, the clone, ParametricEQ, device table) visible again on the result step. The engine never lost them; the redesign hid them in a sheet.
2. **EQ editor** (DONE, merged b98abf6; knob gesture and pinned graph need a phone check):
   - Sunrise is the default band colours, with no browns in the presets;
   - a Randomise colours action;
   - Android only: denser knobs that don't change while you scroll, and the graph pinned at the top.
3. **Themes** (DONE, merged b277ab3; open: true black still flattens wallpaper surfaces to grey, graph accents don't follow the theme):
   - "colours from your wallpaper" actually recolours the app and says what changes;
   - a Colourful Material 3 theme;
   - custom themes with save, load and presets, shared with Windows.
4. **Compare and rigs** (DONE, merged d2621a7; the Windows-only "Build from two databases…" needs the network, while Android only imports a converter file):
   - reference targets kept apart from the compared curves (e.g. JM-1 DF and Super 22 over Performer 5+2 vs DUNU 242);
   - squig-style tilts at the bottom (tilt, bass, treble, ear gain);
   - a "Load converter…" for 711↔5128, behind an acknowledgement dialog;
   - target curves are never blocked by rig.

## IN FLIGHT at the 2026-12-13 session (resume here)

### 000. Theme gallery, live theme engine, a hint of depth, Windows polish (started 2026-12-13, on beta)
**Released so far:** 9.1.0-beta.9 (2026-12-12) = the Windows look that follows Android (section 00 below). Nothing of the gallery work is
pushed or released.

**What the user approved (2026-12-13):** concept B, a theme gallery, shown as an interactive mockup ("bang on, lets go with that"):
- Material Flat / Glass ("Current" is renamed Flat) and Mode Dark / Black / Light, above theme cards ordered subtle → colourful
  (Graphite, High contrast, Slate, Ocean, Forest, Sunset, Colourful, then custom themes, then "Make your own").
- Everything applies live, with no restart. Text stays legible in every combination.
- A tiny hint of skeuomorphism: soft card shadow and top edge-light, button sheen, sunk inputs, a shadow on the switch thumb.
- A polish pass:
  - the top tab row centred, with no box in Glass
  - the library / Level match / 711↔5128 row as one tidy bar
  - Source and Target cards aligned
  - corners and strips made consistent
- Make your own: guided (curated colour wheel + Subtle↔Colourful), no hex boxes.

**Docs:**
- Spec: `docs/superpowers/specs/2026-12-13-theme-gallery-design.md` (read "Calls made after the builder check").
- Plan: `docs/superpowers/plans/2026-12-13-theme-gallery.md` (7 tasks; the depth values are in Task 4).
- The SDD ledger, briefs, reports and reviews are in `.superpowers/sdd/2026-12-13-theme-gallery/` (git-ignored; still on disk):
  `progress.md` has every ruling; `constraints.md` has the binding constraints given to workers.

**Where it stopped:**
- **Task 1 is done** (`14820bc`): shared theme data, the names Graphite / Slate, colourfulness 0–3 in `themes.json`, and the Glass wash
  cap `[0.20, 0.32, 0.44, 0.55]` in `styles.json`, applied by Python and Kotlin. The vectors were regenerated. Tests at the time:
  Python 1047, single-file 738, Android 323 (uncached).
- **The Task 1 review found an Android bug:**
  - `ThemeStore.saveAs` keeps a preset's colourfulness until a restart. The fix sets `level = null` at `ThemeStore.kt:72` and `:38`, plus a test.
  - Also: wallpaper (dynamic) schemes use colourfulness 1 (`Theme.kt:~117`), `loading.py:~417` uses `themes.colourfulness(spec)` of
    the saved theme, and a stale test name is renamed in `tests/test_glass_qss.py:~1686`.
- **The fix was running when the session ended.** Its edits may be left uncommitted in `Theme.kt`, `ThemeStore.kt`, `ThemeTest.kt`,
  `loading.py`, `theme_editor.py`, `test_glass_qss.py`, `test_loading.py` and `test_themes.py`. Next session:
  - **If `git log` shows a "Task 1 fix" commit after `14820bc`:** run a scoped re-review against `task-1-review.md`.
  - **If not:** check `git diff` against the four items above and finish them (or `git stash` and re-dispatch). Then run the Python
    suite, the single-file test and Android uncached, and commit.

**Next:** Task 2, the live theme engine (`style.apply_look` + `style.LOOK.changed`, restyle hooks, Glass on and off live, plus a
pixel test that a live-switched window equals a fresh one). Then Task 3 polish, Task 4 depth, Task 5 gallery + Make your own,
Task 6 Android parity, Task 7 checks and builds, then the final director review and one fix wave.

**How the work is run** (the user asked for cheap subworkers, Opus checks and a code review at the end):
- One Sonnet implementer per task, then an Opus or Sonnet task reviewer, a fix round, and a scoped re-review.
- Generate briefs and review packages with the SDD skill scripts.

**Verify workers' claims yourself:**
- **Android:** run `--no-build-cache cleanTestDebugUnitTest testDebugUnitTest` and check the XML timestamps. Two workers reported
  stale passes, from cache replay and from a run made before the last edit.
- **Python and screenshots:** run the full Python suite yourself after each task. Take real-font screenshots with
  `QT_QPA_FONTDIR=C:/Windows/Fonts`. Scratch scripts in the session scratchpad can be overwritten by workers, so give lead scripts
  their own names.

## Earlier: IN FLIGHT at the 2026-12-12 session

### 00. Windows look follows Android (2026-12-12): built on beta, not pushed, not released
- Spec `docs/superpowers/specs/2026-12-12-windows-look-design.md`, plan `docs/superpowers/plans/2026-12-12-windows-look.md`;
  6 tasks + final review + one fix wave (beta b938d50..HEAD). Android's resolved default scheme and chart colours
  are shared in `squigmatch/data/default_scheme.json` (Kotlin `DefaultSchemeExportTest` writes it with
  `SQUIGMATCH_WRITE_DEFAULT_SCHEME=1`); Windows palettes come from `themes.roles_to_palette`.
- Android tests: Gradle's build cache replays old results (Python files aren't inputs) — run
  `--no-build-cache cleanTestDebugUnitTest testDebugUnitTest` and check XML timestamps. CI never runs the Kotlin tests.
- Left for later: a keyboard focus ring on the tab bar (QSS works, but the tab bar takes focus at launch).
- Saved for later (user, 2026-12-13): run the Android Kotlin unit tests in CI (`tests.yml`, uncached Gradle) — the
  Android half of the parity checks only runs locally today.

### 0. Glass style (2026-12-09..12): built on beta, not pushed
- Spec `docs/superpowers/specs/2026-12-09-glass-style-design.md`, plan `docs/superpowers/plans/2026-12-09-glass-style.md`;
  all 11 tasks done, each reviewed, plus a final whole-branch review and one fix wave (beta 2ffc6a3..cc3e2d8).
- Shared values `squigmatch/data/styles.json`; shared contrast vectors `tests/data/glass_vectors.json` (Python and
  Kotlin both reproduce them). Current style is pixel/byte-identical (refs in `tests/data/glass_current/`).
- Before tagging: run the Tests workflow on beta (the pixel-exact Current refs have never run on CI), a manual pass
  on the built exe (dialogs with their own opaque QSS, light swatch outline), and a phone check (frame times while
  dragging a ball/knob; wallpaper colours; an Android 7–11 phone for the solid bars).
- Pre-existing, not Glass: in the light family ORANGE/RED status text is 1.97/3.18:1 on the window in Current too.
- Device tab shows "Show all USB devices" twice when no device is found (button + checkbox) — pre-existing.

## Earlier: IN FLIGHT at the 2026-12-08 session

### 1. What happened 2026-12-06..08
- Unpublished betas 4-6 were folded into **9.1.0-beta.7** (one changelog section); their local tags were never pushed.
- Self-review fixes C1-C7 etc. (findings + evidence: `Documents/SquigMatch Local Releases/9.1.0-beta.6_37696c7/REVIEW.md`).
  The user and two external AIs are reviewing beta.6; act on their findings when they arrive.
- Band set points: Add band fills 20, 32, 63, 125, 250, 500, 1k, 2k, 4k, 8k, 12k, 16k first to last; "Remove band"
  removes the last band (Windows + Android).
- The CI exit hang: fixed locally (tasks are never terminated; hard exit around stuck tasks). Check it held on CI in
  the beta.7 release run.
- Rust: feasibility study `docs/plans/rust-feasibility.md` (Stage 0 = vectorise the fit objective in numpy first;
  baseline `py -3.10 tools/bench_fit.py` ≈ 3.2 s per 10-band fit).

### 2. Backlog from the user's list (2026-12-08), not started
- Debug Bluetooth further; Bluetooth LE mode; USB + Bluetooth on the same dongle (combo dongles). Needs hardware
  plugged in (user: none yet).
- DAC icons: imported photos with attribution vs coloured stencils (decide with the user).
- Code shakedown start to finish (internal); structure/layout shakedown by Gemini / Codex (external, user-run).
- Themes: a flat and a colourful mode for both apps. Keep refining the layout; optimise sliders, knobs, "balls"
  (graph handles).
- Rust conversion: only after Stage 0/1 gates in the study.

### 3. Device work done this session (all merged, pushed)
- **Catalogue v2** (`devices/catalogue-v2.json`, schema 2, 21 DACs from the user's "dac notes.txt" list): it is
  **signed and PUBLISHED** on the public repo's `devices` release (verified: signature OK with the app key, 21
  entries). Re-publish with `gh workflow run devices.yml -R 3nz0fred/squigmatch --ref beta` (version 2 published 2026-12-08). It also runs
  on push of the catalogue files to main/beta.
- TRN Black Pearl: v1 = the user's unit, which reports "TTGK TE-C" (built-in, verified). v2 = the catalogue
  entry, which has different electronics, the same 3302:43E8 id, and is matched by its "BLACK PEARL" product
  string.
- Hardware facts (2026-12-06):
  - The KA15 and Melody pre-gain registers store whole dB only, truncating toward 0. They accept -30..+13
    without clamping.
  - Retro Nano over USB:
    - The FiiO protocol works only on HID interface 3 (usage page 0xFF00); discovery now prefers 0xFF00.
    - It never answers the pre-gain GET, so it is treated as having no pre-gain.
    - Slot 160 is writable (verified write and read-back).
    - Selecting 0-6, 8-11 and 160 sticks; 7 and 240 don't. It was on slot 8, meaning unknown; off=11 is
      unconfirmed.
- From the fact-check (devicePEQ + Contour PROTOCOL.md):
  - JIEZI uses report 7, off 240.
  - JA11 uses user slot 3, off 4, with a +12 dB pre-gain offset quirk.
  - JM12 and AD1: 5 bands, no pre-gain, ×0.5 frequency; AD1 is KT Micro, not WalkPlay.
  - CHU II: shelves ±6 at Q 0.7-1, 10 Hz.
  - Protocol Max: ±12, pre-gain -30..0, LP/HP.
  - Allegro ×0.5 (the sources conflict; went with the measurement).
  - Micro and Echo-A: HS emulated as LS plus pre-gain (quirk `hs_via_ls_preamp`). Untested on hardware;
    the fit now leaves room for the pre-gain it adds (beta.7).
- Bluetooth EQ (Retro Nano GAIA v1 BLE, BTR17 GAIA v3 SPP) works on Windows hardware. Android Bluetooth and
  the TE-C fix are NOT yet tested on a phone.

## Also still open
- The sticky header can't show the subsection inside Fit ("2 Fit · More options").
- True black mode turns wallpaper surfaces grey, and graph line colours don't follow the app theme.
- The squig tilt numbers on Android can only be changed with the sliders, not typed in.
- Windows Compare has no library-browser button; it uses search only.
- Nothing from Android Compare or the redesign has been run on a phone yet.

## How to resume
- Local backups: `py -3.10 tools/backup_local.py` writes a dated folder to `Documents/SquigMatch Backups/`, with all branches as a git bundle, progress notes, design files and TRANSITIONS.md. `INDEX.md` there lists every backup.
- Branches named `worktree-agent-*` that are not yet merged into `beta` hold unmerged agent work:
  `git branch --no-merged beta`.
- Review each one's diff, then merge it into `beta` with `git merge --no-ff`. CHANGELOG conflicts: keep both sides.
- Then run:
  - the Python tests: `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q tests`;
  - the Android build and unit tests;
  - the Windows build and its smoke test.
- Push `beta` only. Cut the next beta from beta with `release.py` if the user asks. Before cutting, run a release-variant Gradle task (e.g. `:app:lintVitalAnalyzeRelease`), not only `assembleDebug`.
