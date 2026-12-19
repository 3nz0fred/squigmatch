# SquigMatch roadmap: tiers and target list

Last updated: 2026-12-19. This file merges three sources:

- **Our roadmap (Claude):**
  - phases 1–6;
  - Glass, the Windows look, the theme gallery and Compare;
  - the Fit EQ connected device;
  - the open items in `docs/plans/next.md`.
- **The Antigravity roadmap:**
  - the Device EQ overhaul in `docs/plans/device-eq-overhaul.md`, phases 0–5, all done and released in 9.1.0;
  - the Windows UI options study and mockups from 2026-12-15/16, saved in `.design/antigravity/` (git-ignored):
    - `options-analysis.md`: the four options, with effort, cost and licence;
    - `option3_compose_desktop_mockup.html`: revision 1, Compose Multiplatform;
    - `option4_tauri_web_mockup.html`: revision 1, Tauri and a web UI;
    - `squigmatch_rev2_full_windows_mockup.html`: revision 2, the full Windows feature set, a Glass intensity slider, a theme strip and True Black, a Ctrl+K search and an A/B bar.
- **The user's list of 2026-12-19:** live devices only, the device lock, Android theme boxes, Compare "find similar", and a TWS datasheet import.

## How the two roadmaps line up

- **They don't conflict.** Everything both of them planned up to now is done and released (9.1.0 stable, 9.2.0-beta.1). The one big open item is in the Antigravity study: **which UI technology Windows uses next**.
- **That decision changes how every later UI item is built.**
  - Under Option 3 (Compose Multiplatform), a screen is built once and used by Android and Windows.
  - Under every other option, it is built twice, in Qt and in Compose.
  - So the feature work in tier 2 should be built engine-first (shared Python in `squigmatch/` and the bridge), and its UI should wait for the decision where it can.
- **A cost to know about.** The Qt look engine from December (Glass, the theme gallery, the depth hint and their pixel tests) would be replaced on Windows by Option 3 or 4. It keeps shipping until the new UI matches it feature for feature.

## Tier 0: now (bugs and work in progress)

| ID | Target | Platforms | Status |
|---|---|---|---|
| T0.1 | Fit EQ offers only a device that is connected right now. A paired BTR17 that is switched off must not show as "(connected)". Refresh about every 5 s while Device EQ is hidden. | Win + Android | in progress (worker) |
| T0.2 | Device lock: picking a device greys out the Fit settings it fixes (bands, boost/cut, Q, frequency range, shelves) and sets them to suit it. Switching away restores your values. Profiles save your values, not the forced ones. | Win + Android | in progress (worker) |
| T0.3 | Flaky test `test_make_your_own_opens_no_stray_windows`: a Qt crash on shutdown about 1 run in 5 (3 of 15 on both main and beta). | Win tests | open |

## Tier 1: the visual overhaul (Antigravity's plan)

| ID | Target | Status |
|---|---|---|
| T1.1 | **Decided on 2026-12-19: Compose Multiplatform** (the user chose "if so lets execute everything and start the transition"). The design and phases are in `docs/superpowers/specs/2026-12-19-compose-transition-design.md`. Work happens on the `compose-transition` branch and is merged into beta at the end of each phase. | **decided** |
| T1.2 | **Proof of concept (2–3 days)** on a branch: <br>- move Theme, Glass, ResponseChart and the Match screen into `commonMain`; <br>- open a desktop window; <br>- connect it to `squigmatch_mobile/bridge.py` through a local Python worker. <br>Go/no-go checks: <br>- smooth on Windows; <br>- the installer size is acceptable; <br>- start-up time; <br>- the Python worker survives sleep and resume; <br>- device access (HID, WinRT Bluetooth) and the APO push work through the worker. | after T1.1 |
| T1.3 | Migrate the screens in this order: Match (IEM/Headphone), Compare, EQ editor, Device EQ (desktop adapters), Presets and Settings. The Qt app keeps shipping until the new UI matches it. | after T1.2 |
| T1.4 | **Visual target: Reference design 1 and Reference design 2** (version 2, frozen on 2026-12-19 in `.design/overhaul/reference-2/`: Match, Compare + Find similar, Device EQ, EQ editor, phone layout, theme engine). Reference design 1 (approved by the user on 2026-12-19, frozen in `.design/overhaul/reference-1/`, git-ignored). It is a hybrid of Fluent and Instrument: <br>- a full-width match area at the top (Source ⇄ Target, the result, a big Fit EQ button); <br>- numbered steps; <br>- lifted surfaces and Fluent-style controls that look pressable; <br>- sentence-case Segoe UI, with mono only for numbers; <br>- the ±1 dB target band, the regions strip and numbered filters; <br>- Glass on by default; <br>- the shared theme engine (Dark, Black and Light, the 7 themes plus Amber, legibility and curve-colour rules). <br>It supersedes Antigravity's revision 2 mockup. Later refinements go in `.design/overhaul/hybrid.html`. | with T1.3 |
| T1.5 | Packaging and CI: <br>- jpackage, or the existing installer, plus the Python sidecar; <br>- signed updates kept (never regenerate the keys); <br>- the Android Kotlin unit tests run in CI (saved for later by the user, and needed by then anyway). | with T1.3 |
| T1.6 | Android theme tidy: square solid boxes on the Save and backup page that ignore the theme. The user said "later". It comes almost free with T1.3; otherwise it's a small Compose fix. | later |

## Tier 2: features

| ID | Target | Notes | Status |
|---|---|---|---|
| T2.1 | **Compare: find similar.** <br>- When you add an IEM, offer "List IEMs that sound similar". <br>- It shows a ranked list of up to 25. <br>- 1 to 10 of them can be shown on the graph. <br>- Shown with the EQ of each one in the list. | Needs a short design first: <br>- the similarity measure, e.g. the level-matched difference over 20 Hz–10 kHz, maybe weighted, and same-rig only or 711↔5128 compensated; <br>- the data source: the squig index already downloaded; <br>- precomputing curves on a common grid for speed. <br>Build the engine in shared Python, then both UIs. | to design |
| T2.2 | **TWS datasheet import.** The user is building a datasheet (Mirage, U.C.T.S., Space Travel, Sparks…). | Fit-only profiles (bands, gain/Q/frequency limits, shelves) can be imported straight from the spec columns. Writing EQ directly needs a protocol driver per chip family; the datasheet alone doesn't give that. | waiting for the datasheet |
| T2.3 | **Moondrop Mirage direct EQ.** | It needs to know whether the MOONDROP app gives the Mirage custom PEQ, plus an Android HCI snoop log. Read-only until the user says so. | waiting on the user |
| T2.4 | Bluetooth follow-ups: Bluetooth LE mode, combo USB+BT dongles, the Retro Nano over BLE (UNREACHABLE while Classic was active). | Needs hardware on the desk. | open |
| T2.5 | **EQ presets and shape adjusters** (the user's idea, 2026-12-19): range boost/cut (sub-bass, bass, male and female vocals, treble, air, all reversible), overall shapes (V, strong V, W, L, tilts), an amount control, stacking, and ready-made presets that can be sent or exported. | Plan: `docs/plans/eq-shapes.md`. Demo: `.design/overhaul/eq-shapes.html`. To be built with the Compose EQ editor (phase 5). | planned |

## Tier 3: polish and loose ends

Several of these are Qt-only. They lapse if T1 goes ahead.

| ID | Target | Platforms |
|---|---|---|
| T3.1 | The sticky header can't show the subsection inside Fit ("2 Fit · More options"). | Android |
| T3.2 | True Black turns wallpaper surfaces grey, and graph line colours don't follow the theme. Check whether the theme gallery fixed this. | both |
| T3.3 | Squig tilt numbers on Android can only be set with the sliders, not typed in. | Android |
| T3.4 | Windows Compare has no library-browser button; it only has search. | Windows (lapses under T1) |
| T3.5 | Run Android Compare and the redesign on a real phone. | Android |
| T3.6 | DAC icons: photos with credit, or coloured stencils. | both (decide) |
| T3.7 | A code shakedown from start to finish, plus an outside structure review (Gemini or Codex, run by the user). | both |
| T3.8 | The Bands value after unplugging a few-band device. Fixed by T0.2. | both |

## Tier 4: later or gated

| ID | Target | Gate |
|---|---|---|
| T4.1 | Rust core conversion (`docs/plans/rust-feasibility.md`). | Deferred by the user; only after the study's Stage 0/1 checks. |
| T4.2 | macOS and Linux desktop builds. | Nearly free under T1 Option 3. Hardware and signing to be decided. |

## Done (for reference)

- Phases 1–6.
- Device PEQ for FiiO, WalkPlay and KT Micro, plus the signed device catalogue (schema 2).
- Compare on both platforms.
- The Android redesign and parity.
- Glass.
- The Windows look follows Android.
- The theme gallery and live theme engine (9.1.0).
- The Device EQ overhaul, phases 0–5 (9.1.0).
- New devices: BTR17 HID, Tanchjim Bunny G.
- The Fit EQ connected device on Windows and Android (9.2.0-beta.1).
