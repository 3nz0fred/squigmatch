# Work in progress (hand-off notes)

**Published:** `9.1.2` stable (2026-12-23) and `9.2.0-beta.5` beta (2026-12-22). What comes next is in [ROADMAP.md](../ROADMAP.md).

**Older notes (2026-12-20), kept for history.** `origin` = 3nz0fred/squigmatch.
- `main` = `f411da2` (9.1.0 stable). `origin/beta` = `0ee67fd` (9.2.0-beta.1, 2026-12-17).
- Local `beta` = local `compose-transition`: Fit EQ live devices + device lock, roadmap, and **Compose phases 1, 2 and 3 complete**. **Not pushed.**

## PICK UP HERE (2026-12-20)

**Start with `docs/plans/handoff-2026-12-20.md`.** It is the working checklist: where everything is, the steps to resume, the user's phone, desktop and hardware checks, task lists for phases 4–8, and every outstanding major and minor item.

**Everything is logged in `docs/plans/compose-transition-status.md`:**
- Part A: every commit, test count, image, prototype, demo, ruling and parked item.
- Part B: the step-by-step roadmap, phases 4–8, plus the checks only the user can do.

**Phase 3 (Match parity on Android and Windows) is done:**
- 617 Kotlin tests, verified by the lead;
- whole-phase Opus review GO;
- merged into local beta.

Next, in order:
0. **Visual sitrep (2026-12-21):** the current Match is far from the v2 board. See handoff §7 and `.design/overhaul/sitrep-v2-vs-current.html`. The user must answer decisions D1–D6, then build "Match v2 polish" (P1–P15).
1. Phase 4 (B4): start with B4.0, the phase 3 leftovers plus real-screen render tests for :app. Then write the phase 4 plan (Compare + Find similar) and run it the same way.
2. **Before the next beta release** (whenever the user asks for one), do the phone and desktop checks in B-U. The APK is `android/app/build/outputs/apk/debug/app-debug.apk`, built 2026-12-20.
3. Phases 5–8 follow Part B. Phase 8 (retiring Qt and the one-file GUI) needs the user's sign-off.

Standing rules:
- Cheap Sonnet/Haiku workers; Opus reviews.
- Workers stop only their own PIDs.
- Window grabs use PrintWindow and are opened before being kept.
- No real device is touched without the user's say-so; never the Moondrop earbuds.
- Never push without asking.
- Back up after each working revision.

Still waiting on the user:
- BTR17/KA15 Fit EQ hardware checks;
- TWS datasheet;
- Moondrop Mirage PEQ question;
- whether the "Save/backup" boxes were the Device EQ area;
- when to push beta or cut 9.2.0-beta.2.

## Earlier hand-off (2026-12-19 04:30): history below. Its Fit EQ test runs were finished in phase 0 (single-file 856 OK, Android 371 green); the hardware checks are still waiting on the user.

## IN FLIGHT

### Fit EQ: live devices and device lock (2026-12-19, on beta, not pushed)
**What the user asked for:**
- The Fit EQ device list must show only the device that is active right now. Before this, a powered-off BTR17 still showed as "(connected)".
- Picking a USB, Bluetooth or DAC device must grey out the settings it controls and set them to suit it. Leaving the device must restore the user's previous values.

**What was built** (Sonnet worker, then an Opus review and a Sonnet re-review, two fix rounds):
- `92a31b8`: only a device present right now is offered.
  - A Bluetooth device counts only if Windows reports it connected (`params["connected"]`).
  - A quiet refresh runs every 5 s while Device EQ is hidden. It uses `discovery.list_presence_desktop()`: HID enumeration only, plus a fresh WinRT status read. It never opens a device.
  - Android adds `BtPresence` (asks the profile proxies which devices are connected).
- `6ff0eae`: the device lock, applied as one rule to every Device entry.
  - Each fixed setting (bands, boost and cut, Q, frequency range, shelves) is set to the device's value and greyed, with the tooltip "Set by <device>".
  - A value that already fits stays editable, with a narrower range.
  - The user's own value (the "wish") is stored. Profiles, snapshots and defaults save the wish, never the forced value.
  - The bridge state has `locked` and `wish`.
- `693aca0` (review fixes):
  - A band change made while capped replaces the wish.
  - A failed Android query means "unknown", not off, and the last good answer is kept.
  - A WinRT failure keeps the previous cache.
  - A switched-off Bluetooth selection moves to a connected device, with no read.
  - The Android background poll never auto-reads; `onTabShown()` does the read.
  - `_shut` guard. The hidden refresh is skipped while minimised. The Bluetooth cache is 5 s.
- `d71a523` (re-review fixes):
  - A deliberate user pick is kept (a "user picked" flag, cleared when devices come or go).
  - The Android proxy leak is closed.
  - A "connected" state kept only because status reads failed ages out after 30 s.
- The CHANGELOG `[Unreleased]` has Fixed and Changed lines for both features.

**Known limits:**
- Android connection detection has not been tried on hardware.
- A newly plugged device clears a deliberate pick of an offline Bluetooth device. This is by design.
- A value outside the device's range is shown greyed at the device limit. This was the lead's ruling, and the user has not objected.

### UI overhaul: mockups and Reference design 1 (2026-12-19)
**Where things are:**
- All mockups are in `.design/overhaul/` (git-ignored, but included in local backups). To view them, run the `design-mockups` server in
  `.claude/launch.json` (py http.server on port 8765, serving `.design/`) and open `http://localhost:8765/overhaul/`.
- The full notes for every round are in `.design/overhaul/README.md`.
- The mockups use real data: an engine fit, an engine similarity ranking, and the user's own KA15 slots, plus the real theme generator (`themes.js` from
  `squigmatch/ui/themes.py` `generate_roles`).

**The rounds:**
- **Round 1** (`index.html`): A = Fluent/WinUI 3, B = Material 3 Expressive, C = Instrument.
- **Round 1b** (`themes.html`): the theme engine on A and C. Dark, Black and Light; the 7 gallery themes plus Amber; Flat or Glass. It includes the legibility readout,
  the light-mode signal split, and curve-colour collision rules.
- **Round 2** (`hybrid.html`): the A+C hybrid. The user approved it: "hell yeah brother, this is it". It is **frozen as Reference design 1** in
  `.design/overhaul/reference-1/` (self-contained; do not edit). `hybrid.html` is the working copy, with live controls, a graph readout and a fit animation.
- **Round 3** (`compare.html`): Compare + Find similar. 75 IEMs were ranked against the Blessing 2 (level-matched RMS from 20 Hz to 10 kHz, treble counting half),
  with real 8-band EQs for the top 25 (`similar.js`, made by the scratchpad script `similar_data.py`).
- **Round 4** (`device.html`): Device EQ, on the user's real KA15 slot memory (`device.js`).
- **Round 5** (`phone.html`): the Android phone layout. Four screens with a glass action bar and a five-tab bottom bar.
- **Round 6** (`editor.html`): the EQ editor. Live biquad maths, draggable bands, working Knobs/Faders/Table views, menu items as buttons.

**What the user liked and disliked** (also in memory `reference-design-1`):
- They want matching first, every setting visible, controls that look pressable, lifted dark surfaces, and Glass with colour.
- They don't want: the "military" look, web UIs, iOS icons on Android or Windows, or Antigravity's generic AI-dashboard look.
- They like Material 3 with glass on Android.

**The roadmap** is `docs/plans/roadmap.md`: tiers T0–T4. It merges the Antigravity plans with ours, and T1.4 is Reference design 1.
The Antigravity material is described in memory `antigravity-plans`: copies in `.design/antigravity/`.

### Released earlier: Fit EQ connected device (9.2.0-beta.1, 2026-12-17)
- The spec is `docs/superpowers/specs/2026-12-16-fit-connected-device-design.md`. The Windows commits are `20bd284`, `e71f8c2` and `329a7dc`; the Android commits are `b7c7ef6`, `9149b0f` and `d6a22db`.
- Tests set `SQUIGMATCH_NO_DEVICE_SCAN` (`tests/__init__.py`), so a device plugged into the PC can't change test results.

### Other open items from the user (2026-12-19)
- **Compare "find similar":** the feature is designed in the round 3 mockup. Not built (roadmap T2.1).
- **Android theme tidy-up:** the Save/backup page has square, unthemed blocks. The user said "later" (T1.6).
- **TWS datasheet:** the user is building one (Mirage, U.C.T.S., Space Travel, Sparks…).
  - Its spec columns can become Fit-only profiles straight away.
  - Writing EQ to the earbuds needs a protocol driver for each chip family.
- **Moondrop Mirage:** see below. Still waiting on whether the MOONDROP app gives the Mirage custom PEQ.

### Known flaky test (pre-existing, not from this work)
- `tests/test_appearance.py::GalleryTests::test_make_your_own_opens_no_stray_windows` crashes at Qt shutdown
  (0xC0000005) about 1 run in 5, measured 3/15 on both `main` (`f411da2`) and beta.

### Moondrop TWS (waiting on the user)
- No public EQ protocol found for the earbuds. Fit-only works today.
- The user confirmed (2026-12-17): the TWS set is the **MOONDROP MIRAGE**. Moondrop's app has a 5-band PEQ for some TWS
  (Space Travel 2, Pudding), saved in the buds; no source says the Mirage has it.
- Needed from the user: does the MOONDROP app show custom PEQ (bands) for the Mirage, or only presets?
  Never send anything to the earbuds without the user's say-so.

### Housekeeping done 2026-12-17
- Every local side branch (`worktree-agent-*`, `editor-colours`, `themes-rework`) was already in beta and was deleted.

### Saved for later (user)
- Run the Android Kotlin unit tests in CI (`tests.yml`, uncached Gradle).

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

## Earlier: the 2026-12-13 session (all done; released in 9.1.0, the notes below are history)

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

**Where it stopped (paused by the user, 2026-12-13 evening):**

| Task | State | Commits |
|---|---|---|
| 1 Shared theme data (names, colourfulness, wash cap, Win + Android) | done, reviewed, fix done | `14820bc`, `74ac495` |
| 2 Live theme engine (`style.apply_look`, `LOOK.changed`, `on_look`, `LOOK_SERIAL`, Glass on/off live, no restart) | done, reviewed, fix done | `39251d4`, `7c8f26e`, `29ca46a` |
| 3 Polish (centred tab row, `QFrame#toolbar` bars, aligned Source/Target, framed variant combo, pill ☆/Mine, Glass text contrast over every text colour, Win + Android) | done, reviewed, fix done | `a5e5252`, `c37aaf7` |
| (user) panels never touch: `style.GAP` = 12 on both splitters + Compare column, `tests/test_card_gaps.py` | done (lead) | `d5561f4` |
| 4 A hint of depth (`depth.py` nine-slice shadow for every panel, edge-light, sheen, sunk inputs, thumb shadow) | done, reviewed, fix done | `4f81819`, `5d9f671` |
| 5 Appearance gallery + Make your own (`ui/appearance.py`, `themes.readable`, theme_editor.py removed) | done, reviewed, fix done | `c3a2080`, `6b256be` |
| 6 Android parity ("Flat" label, gallery thumbnail cards with dots, Flat depth hint, readability filter & fallback) | done, reviewed, fix done | `7b64992`, `dcf4022` |
| 7 Checks, builds, final review | done | `e5b361f`, `59c415e`, `fcc264e` |

**Paused at `2026-12-14 02:38Z` — Pickup state:**
- `beta` & `origin/beta`: `fcc264e` (Tasks 1–7 + Whole-Branch Director Review fix wave `59c415e` + parallel CI split `fcc264e`).
- `main` & `origin/main`: `782160b` (SEO + GitHub Pages landing site).
- GitHub Pages: **live (`built`)** at <https://3nz0fred.github.io/squigmatch/> (`main /docs`), repo homepage URL updated.
- CI run `49198673859` (<https://github.com/3nz0fred/squigmatch/actions/runs/49198673859>) on `beta` (`fcc264e`): `engine-on-android-versions` passed (1m28s); `test` and `test-single-file` running in parallel with 30m timeouts.
- Verified local artifacts in `dist/new/`: `SquigMatch.exe` (89 MB, smoke-tested), `squigmatch-cli.exe` (88 MB, smoke-tested), `SquigMatch.py` (1,247 KB, smoke-tested), `SquigMatch.apk` (129 MB).
- Latest `--builds` backup: `2026-12-14_0159_beta-59c415e` (314.1 MB), in the local backup folder.

**Pickup checklist:**
1. Check CI run `49198673859`: `gh run view 49198673859` (confirm `test`, `test-single-file`, `engine-on-android-versions` all green).
2. Push this hand-off commit on `beta` and cut `9.1.0-beta.10`: `py -3.10 packaging/release.py cut 9.1.0-beta.10 --push --skip-tests`, then `py -3.10 tools/backup_local.py`.
3. Manual checks: Windows desktop `dist/new/SquigMatch.exe` (title bar colour after live switch, Glass close Event Viewer check, Glass Dark frosted sign-off) and Android phone check on `dist/new/SquigMatch.apk`.
4. SEO follow-ups: upload Social Preview (`docs/screenshots/desktop.png`) in GitHub Settings → General, submit `https://3nz0fred.github.io/squigmatch/sitemap.xml` in Google Search Console, and share on `r/iems` / Head-Fi / ASR for backlinks.

**Next, in this order:**
1. **Finish the Task 5 fix and its re-review** (above).
2. **Push `beta` to GitHub, then do a Windows build.** The user asked for this before any Android work (2026-12-13).
   - `origin/beta` is at `89065f6`, the beta.9 release. Everything above is local only.
   - Push, then run the Tests workflow by hand on beta. tests.yml only runs on main and PRs:
     `"/c/Program Files/GitHub CLI/gh.exe" workflow run tests.yml --ref beta`
   - Build with `py -3.10 packaging/build.py`, then `py -3.10 packaging/smoke_test.py dist`.
   - Copy the binaries to `dist/new`, then `py -3.10 tools/backup_local.py --builds`.
   - Real-desktop checks: run the built exe and look at the title bar colour after a live look switch, plus the exit crash
     (Glass with curves loaded, then close; check Event Viewer).
3. **Task 6, Android parity:**
   - "Flat" label
   - theme cards in gallery order with dots, in the chosen material and mode
   - the depth hint in Compose
   - Glass text contrast and the wash cap are already done in Tasks 1 and 3
4. **Task 7:**
   - full Python, single-file and Android uncached + lintVitalRelease runs
   - exe + APK builds
   - screenshots for the user
   - CHANGELOG `[Unreleased]` (see the plan's Task 7 wording)
   - commit and back up
5. **The final whole-branch director review (Opus), one fix wave, then report to the user.**

**Carried to the final review:**
- Nine-slice shadow: a possible seam at fractional scaling (dpr 1.5), and distortion for panels under 70 px.
- `TiltPanel` and `SlotThumb` get no shadow.
- The exit-time GC crash in Glass with curves loaded is pre-existing. It happened 0/9 times on the app's own close path; check it in
  the built exe.
- The title bar colour after a switch needs a real-desktop look.
- The Glass Dark panels became more frosted (alpha 0.14 → 0.49–0.64) under the legibility ruling. Show the user.

**Rulings made** (full list in the ledger `progress.md`):
- From Task 1:
  - dynamic wallpaper colours use colourfulness 1
  - a copy of a preset derives its own level, while an explicitly saved custom level survives a reload
- Live engine:
  - a look serial number is part of every colour or pixmap cache key
  - the Device EQ drop-down stays at its original 230 px
- Glass panels, strips and the toolbar are solved over every text colour (Windows + Android). Panels are more frosted as a result.
- One nine-slice shadow serves every panel, so the band cards are lighter than before.
- The gallery is a wrapping 4-column grid.
- "Edit this theme…" is kept for Rename and Delete; Duplicate is dropped.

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
