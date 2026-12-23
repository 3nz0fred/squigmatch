# SquigMatch roadmap: tiers and target list

Last updated: 2026-12-23. Published: `9.1.2` stable, `9.2.0-beta.5` beta.

## Now and next (2026-12-23)

👤 = only the user can do it.

| Step | What | State |
|---|---|---|
| 1. `9.1.2` stable | Saved lists, settings, comparisons and presets can't be wiped; safer shared codes; search works offline; Android theme freeze. Bug fixes only. | **done**, published on 2026-12-23 |
| 2. Beta fixes | Device undo, BTR17 preset, Android closing during a write, and the same data fixes | **done**: fixed, reviewed and tested; comes with `9.2.0-beta.6` |
| 3. Design round (v2 boards) | Match, Compare, EQ editor, Device EQ, deep blue light mode | **done**; comes with `9.2.0-beta.6`. In progress: Android Device EQ screen to the v2 layout |
| 4. First write tests | KA15, then BTR17, Retro Nano (re-pair first), Black Pearl | 👤 needs a build of steps 2 and 3 |
| 5. `9.2.0-beta.6` | Everything above | 👤 OK to push and publish, then the phone test |
| 6. Finish the new Windows app | Custom theme editor; rig converter from two databases; Equalizer APO per output; About and updates; preset export; default device; icon; clean packaging; start-up time; sleep and resume | not started |
| 7. `9.2.0` stable | The new Windows app next to Qt | after 👤 checks of step 6 |
| 8. Retire Qt | Only when the new app does everything Qt does | 👤 sign-off |

The tiers below keep their numbers and history. They merge three sources:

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
| T0.1 | Fit EQ offers only a device that is connected right now. A paired BTR17 that is switched off must not show as "(connected)". Refresh about every 5 s while Device EQ is hidden. | Win + Android | **done** (`beta.2`) |
| T0.2 | Device lock: picking a device greys out the Fit settings it fixes (bands, boost/cut, Q, frequency range, shelves) and sets them to suit it. Switching away restores your values. Profiles save your values, not the forced ones. | Win + Android | **done** (`beta.2`) |
| T0.3 | Flaky test `test_make_your_own_opens_no_stray_windows`: a Qt crash on shutdown about 1 run in 5 (3 of 15 on both main and beta). | Win tests | **done** (`beta.5`: offscreen `dark_title_bar` guard + `aboutToQuit` `QPixmap` cache clear + `deleteLater()`) |

## Tier 1: the visual overhaul (Antigravity's plan)

| ID | Target | Status |
|---|---|---|
| T1.1 | **Decided on 2026-12-19: Compose Multiplatform** (`docs/superpowers/specs/2026-12-19-compose-transition-design.md`). Merged into `beta` through `v9.2.0-beta.5`. | **done** |
| T1.2 | **Proof of concept** (`:shared` KMP + `:desktop`, Python sidecar, DX12 64 MB GPU cache cap, Windows chrome/Mica). | **done** (`beta.2`) |
| T1.3 | Migrate Match (IEM/Headphone), Compare, EQ editor, Device EQ (desktop adapters), Presets and Settings. All 6 desktop tabs live; Qt keeps shipping until sign-off and remaining parity gaps close (step 6 at the top). | **done** (`beta.2`–`beta.5`) |
| T1.4 | **Visual target: Reference design 1 and Reference design 2** (frozen in `.design/overhaul/reference-2/`). Shared tokens, Glass/Flat, Dark/Black/Light, 7 bundled themes, Match v2 polish, `Ctrl+K`, `Ctrl+1..6`, live APO/A-B. | **done** (`beta.2`–`beta.5`) |
| T1.5 | Packaging and CI: `jpackage` (`Msi`/`Exe`), `build_compose_desktop.py`, `SidecarBridge.findBundledSidecar`, uncached `kotlin-tests` & `beta` CI triggers green. Remaining: see step 6 at the top. | **mostly done** (`beta.3`–`beta.5`) |
| T1.6 | Android visual unification: single `SmAppTheme` + `SmBackdrop` shell, live Glass blur on `SmBottomBar`, opaque Glass dialogs, unified `Sm*` fields/buttons/segmented/sliders across all 6 screens + `AbCard`/`RigConverter`/`ThemeEditor`, `360dp` & Light-mode fixes. | **done** (`beta.5`) |

## Tier 2: features

| ID | Target | Notes | Status |
|---|---|---|---|
| T2.1 | **Compare: find similar.** Overhauled in `beta.5`: Entire range (`10k`/`full`), 7 acoustic bands, custom Hz range, live progress bar + 60-line log + Stop, bounded online fallback, auto-detected kind, working "Use as target", live on **Android, Compose Desktop, and Qt6 Windows** (`FindSimilarDialog`). | Shared Python (`squigmatch/similar.py`) + bridge + Compose + Qt6. | **done** (`beta.2`, overhauled `beta.5`) |
| T2.2 | **TWS datasheet import.** The user is building a datasheet (Mirage, U.C.T.S., Space Travel, Sparks…). | Fit-only profiles (bands, gain/Q/frequency limits, shelves) can be imported straight from the spec columns. Writing EQ directly needs a protocol driver per chip family; the datasheet alone doesn't give that. | waiting for the datasheet |
| T2.3 | **Moondrop Mirage direct EQ.** | Waiting for information from the user. | waiting on the user |
| T2.4 | Bluetooth follow-ups: Bluetooth LE mode, combo USB+BT dongles, Retro Nano over BLE (`use_cached_services=True` connects in 0.40 s, `start_notify` disconnects — needs unpair/re-pair on Windows). | Needs hardware on the desk. | open |
| T2.5 | **EQ presets and shape adjusters**: range boost/cut (6 range shapes), overall shapes (6 shapes), 6 ready-made presets, amount control, stacking, reversible. | Shared `eq_shapes.json` / `eq_shapes.py` live on Desktop (`beta.2`) and Android (`EqShapesCard`, `beta.5`). | **done** (`beta.2` / `beta.5`) |

## Tier 3: polish and loose ends

Several of these are Qt-only. They lapse if T1 goes ahead.

| ID | Target | Platforms |
|---|---|---|
| T3.1 | The sticky header can't show the subsection inside Fit ("2 Fit · More options"). | Android |
| T3.2 | True Black turns wallpaper surfaces grey, and graph line colours don't follow the theme. Check whether the theme gallery fixed this. | both |
| T3.3 | Squig tilt numbers on Android can only be set with the sliders, not typed in. **Done** (`beta.2`, shared Compare). | Android |
| T3.9 | Desktop parity closed by the v2 design round: Compare PNG export and Match A to B, Save as preset and Show pair in the EQ editor. **Done** (comes with `beta.6`). | Windows |
| T3.4 | Windows Compare has no library-browser button; it only has search. (Done in Compose Desktop; lapses if Qt6 retires.) | Windows |
| T3.5 | Run Android `v9.2.0-beta.5` (`Sm*` unification, Find Similar, EQ Shapes, Compare parity) on a real phone. | Android |
| T3.6 | DAC icons: photos with credit, or coloured stencils. | both (decide) |
| T3.7 | A code shakedown from start to finish, plus an outside structure review. **Done** (`beta.5`, Neon review + visual/feature audits). | both |
| T3.8 | The Bands value after unplugging a few-band device. **Done** (`beta.2`, fixed by T0.2). | both |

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
