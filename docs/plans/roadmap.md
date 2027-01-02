# SquigMatch roadmap: tiers and target list

Start with the [Qt retirement checks](windows-qt-retirement.md) and the [Windows checkpoint](windows-checkpoint-2026-12-30.md). The local Compose implementation now covers B17 through B20. The release status below is historical.

## Windows audit on 2 January 2027

The [workflow comparison](windows-qt-parity.md) covers the remaining Qt dependencies, custom
fitting profiles, flat EQ layouts, graph colours, USB visibility and explicit slot names.
The [hosted trial and cleanup verification](windows-qt-retirement.md#hosted-trial-on-2-january-2027) passed at `7b8e4e0`, including migration, repair and removal. The [local acceptance checks](windows-qt-retirement.md#local-acceptance-on-2-january-2027) also cover automatic relaunch, scaling and the previous preview. Keep the existing download
paths until the [acceptance checks](windows-qt-retirement.md#remaining-checks) are signed off.

## Local Windows follow-up on 1 January 2027

The hosted accessibility trial at `d0dd5bf` exposed an obsolete-file issue during rollback. The [runtime cleanup fix](windows-qt-retirement.md#runtime-cleanup-and-trial-at-d0dd5bf) passed locally. Screen-reader output remains open.
The [recovery checks](windows-qt-retirement.md#local-recovery-and-migration-checks-on-1-january-2027)
cover missing program files, a larger synthetic library, interrupted restore and four display scales.
The backup inventory fix passed [hosted tests](https://github.com/3nz0fred/squigmatch/actions/runs/53087506090).
The [verified trial at `418ee3c`](windows-qt-retirement.md#hosted-trial-at-418ee3c) passed Windows Browse paging, shortcut identity, migration, repair and same-version rollback. Keep the [fallback plan](windows-qt-retirement.md#proposed-transition-and-rollback)
in place while the [remaining checks](windows-qt-retirement.md#remaining-checks) are open.

## Windows and EQ work · 30 December 2026

**Done, source only, no release:** C5 (earlier engine start, small gain), C6 (preview installer), C7 (updates inside the app), C8 (GitHub build job, trial verified on 31 December), C9 (own data folder), B2 (start-up defaults and profiles), C10 (one-time copy of the Qt app's data), the faster EQ editor opening and the 256 MB memory default. Details and what was not checked: [30 December handoff](handoff-2026-12-30.md). The packages in `windows-preview` still contain C4.

**C11 verified locally and on GitHub.** [The installer checks](windows-checkpoint-2026-12-30.md#c11-local-verification-30-december-2026)
matched all 396 files on install and upgrade, including the privacy guide and notices.
The [installed preview guide](../../windows-preview/README.md#installed-windows-preview) distinguishes
the Compose installer from the Qt downloads and earlier portable builds.

The [January trial](windows-qt-retirement.md#hosted-compose-trial-on-1-january-2027) at `3f39f4c` passed all builds and packaged migration. Upgrading from the December trial reproduced all 396 files of a clean install. Both builds use the same version. Signed beta upgrades remain open. No release was published.

**B14 implemented locally.** Match and Compare share mouse controls. See the
[preview guide](../../windows-preview/README.md#exploring-match-and-compare-charts).

**Restore implemented locally.** Settings can stage a version backup for the next launch.
See [restoring a backup](../../windows-preview/README.md#restoring-a-backup).

**Faster start measured locally.** The optional [Java class archive](compose-c5.md#optional-local-class-archive-30-december)
saved 295 ms at the median. The ordinary installer stays unchanged.

### Offered and saved for later

Choices that were offered on 29 and 30 December and not picked. All are still to do.

| Item | What it is | Needs |
|---|---|---|
| 👤 Try the preview | Install it, look at the new settings, and say what is wrong | The user |

Not picked and closed, because the other choice replaced them: sharing the Qt app's data folder (the new app has its own), and an installer script without a tested installer (it was built and tested).

**Engine beta update** · [C3 portable check and C4 measurements](engine-beta.md) complete. The C9, installed-copy and C5 work that followed is done.

**Local migration milestone verified.** The packaged preview imported a synthetic Qt library. Its worker fitted, edited and saved a PEQ. Both apps reopened with separate preset lists. See the [remaining checks](windows-qt-retirement.md#remaining-checks). Keep both apps available. Engine work is complete for this cycle. See the [handoff](handoff-2026-12-29.md) and [eight-commit review](eq-engine-review-2026-12-29.md).

**Qt shutdown fixed locally** (`278218e`). A blocked startup update check reproduced the six-second
watchdog failure. Closing the window now waits at most 250 ms for startup checks. Both timing cases
pass with isolated data and offscreen Qt. The original failure did not log which worker was running.

| Order | Deliverable | Evidence needed |
|---|---|---|
| Done locally | One Windows OpenBLAS thread by default and seven fitting changes through `fdf6021`, with review fix `b653199` | Numerical replay matched all eight jobs. Keep Windows timings tied to their measured revisions. |
| 1 | Protect the engine baseline | Reuse the offline cases for regression checks. Exercise Android's pinned libraries and both sides of the 10/11-band transition. Verify old and new desktop launch paths. |
| 2 | Prove the Windows package, C3, C4 and C9 | Installed Compose starts its bundled worker without developer tools, runs an offline self-test and records time to usable search. Separate preview data and confirm uninstall preserves Qt. |
| 3 | Restore continuity, B2, C10, B19 and B20 | Import a copy once. Check profiles, favourites, saved EQs, restart and rollback. Resume must not restart a write or playback. |
| 4 | Close workflow gaps, B12–18 and B4 | Compare the storyboard and Qt with Compose at equal size and DPI. Prioritise graph dragging, fit table, Listen, constrained PEQ preview, device extras, Compare, Browse and rig conversion. Measure C5 and C12 benefits before investing. |
| 5 | Qualify preview and updates, C6–8 and C11 | Check USB and Bluetooth round trips on identified devices, notices, failed update recovery and side-by-side installation. Keep publication and Qt retirement as separate user decisions. |

These are local engineering priorities. The historical release queue below still tracks separate stable, beta, phone and hardware work. Standalone comparison builds and external timers give evidence for C3/C4 but do not close their installed-app requirements. No Windows parity item was closed by a mathematical speedup.

## Release queue recorded on 26 December 2026

👤 = only the user can do it.

| Step | What | State |
|---|---|---|
| 1. Stable fixes | `9.1.2` and `9.1.3` | **done**, published 2026-12-23 |
| 2. Stable `9.1.4` | BTR17 save command and slot reading over USB, DACs that restart after a save, no writes on DACs with another protocol, BT11 slots, Listen thump | **ready** on local `fix-914`, not published. 👤 said "not yet" on 2026-12-26 |
| 3. Beta fixes, design round, EQ tab | Device undo, saved data, v2 boards, deep blue, [eq-start.md](eq-start.md), Wavelet import | **done** on local `beta`, not published |
| 4. More devices | FiiO over Bluetooth and USB, Moondrop DACs, slot names, renamed devices found by address | **done** on local `beta`, not published |
| 5. Device tests | BTR17 over USB: **passed** (user). Left: KA15, Melody, Black Pearl, Retro Nano over Bluetooth | 👤 |
| 6. Phone test | EQ tab, Device EQ and slot screens on a real phone | needs a new phone build, then 👤 |
| 7. Small bugs | See the to-do list below | next, needs nothing from the user |
| 8. Next beta | Everything on local `beta` (a small `beta.6` is on hold at the user's word) | after steps 5 to 7; 👤 yes for the push |
| 9. FiiO over USB, second batch | K15, K17, K17 R2R, K19, then KG13 | straight after the next beta; needs testers |
| 10. Finish the new Windows app | Local implementations through B20. C12 and the [JVM changes](windows-jvm.md) are Windows defaults locally. See the [engine log and endurance checks](windows-engine-log.md). C11 passed on the GitHub candidate. | in progress, [new-windows-app.md](new-windows-app.md) |
| 11. `9.2.0` stable | The new Windows app next to Qt | after 👤 checks of step 10 |
| 12. Retire Qt | Only when the new app does everything Qt does | 👤 sign-off |

### To do

Waiting for the user:

- [ ] Yes or no to publishing `9.1.4`
- [ ] BTR17: read all slots once more after power off and on (nothing saved shows a read after the restart)
- [ ] Device tests of step 5
- [ ] Yes or no to a one-time "same device" link, so Bluetooth slot names show over USB

Claude can start any time:

- [ ] Phone: sliders fight with scrolling; no screen for slot names; USB devices without a descriptor
- [ ] Clicks in Listen when a shelf is dragged; check for crackle while a fit runs
- [ ] No Cancel while a curve is fitted on the Device tab
- [ ] My Library refuses Wavelet files
- [ ] Undo forgets slot names
- [ ] A damaged saved list is moved away without a message; a backup with an impossible slot number
- [ ] Windows: 10 to 20 s freeze when Equalizer APO's file is locked
- [ ] Warning text contrast on strong Glass
- [ ] New labelled phone test build, and new plain Windows builds
- [ ] Run the single-file tests again before the next beta

### Decided and proposed on 2026-12-23

| Topic | State |
|---|---|
| Own Windows audio driver instead of Equalizer APO | **No** (user): driver signing and licensing are not worth it now |
| Managing Equalizer APO from the app (status card, guided install, repair, test) | researched, recommended, 👤 waiting for a yes |
| Wavelet-style engine inside the Android app | researched; the user likes the idea. Proposed first step: a hidden "Engine lab" test screen, 👤 waiting for a yes |
| Google Play | the user wants to publish. The app needs a Play version without its own updater, and 64-bit libraries aligned to 16 KB (Python 3.13, three SciPy functions replaced). 👤 account, ID check, 12 testers for 14 days; 👤 yes for the app work |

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
| T1.3 | Migrate Match (IEM/Headphone), Compare, EQ editor, Device EQ (desktop adapters), Presets and Settings. All 6 desktop tabs live; Qt keeps shipping until sign-off and remaining parity gaps close (step 10 at the top). | **done** (`beta.2`–`beta.5`) |
| T1.4 | **Visual target: Reference design 1 and Reference design 2** (frozen in `.design/overhaul/reference-2/`). Shared tokens, Glass/Flat, Dark/Black/Light, 7 bundled themes, Match v2 polish, `Ctrl+K`, `Ctrl+1..6`, live APO/A-B. | **done** (`beta.2`–`beta.5`) |
| T1.5 | Packaging and CI: `jpackage` (`Msi`/`Exe`), `build_compose_desktop.py`, `SidecarBridge.findBundledSidecar`, uncached `kotlin-tests` & `beta` CI triggers green. Remaining: see step 10 at the top. | **mostly done** (`beta.3`–`beta.5`) |
| T1.6 | Android visual unification: single `SmAppTheme` + `SmBackdrop` shell, live Glass blur on `SmBottomBar`, opaque Glass dialogs, unified `Sm*` fields/buttons/segmented/sliders across all 6 screens + `AbCard`/`RigConverter`/`ThemeEditor`, `360dp` & Light-mode fixes. | **done** (`beta.5`) |

## Tier 2: features

| ID | Target | Notes | Status |
|---|---|---|---|
| T2.1 | **Compare: find similar.** Overhauled in `beta.5`: Entire range (`10k`/`full`), 7 acoustic bands, custom Hz range, live progress bar + 60-line log + Stop, bounded online fallback, auto-detected kind, working "Use as target", live on **Android, Compose Desktop, and Qt6 Windows** (`FindSimilarDialog`). | Shared Python (`squigmatch/similar.py`) + bridge + Compose + Qt6. | **done** (`beta.2`, overhauled `beta.5`) |
| T2.2 | **TWS datasheet import.** The user is building a datasheet (Mirage, U.C.T.S., Space Travel, Sparks…). | Fit-only profiles (bands, gain/Q/frequency limits, shelves) can be imported straight from the spec columns. Writing EQ directly needs a protocol driver per chip family; the datasheet alone doesn't give that. | waiting for the datasheet |
| T2.3 | **Moondrop Mirage direct EQ.** | Waiting for information from the user. | waiting on the user |
| T2.4 | Bluetooth follow-ups: Bluetooth LE mode, combo USB+BT dongles, Retro Nano over BLE (`use_cached_services=True` connects in 0.40 s, `start_notify` disconnects — needs unpair/re-pair on Windows). | Needs hardware on the desk. | open |
| T2.5 | **EQ presets and shape adjusters**: range boost/cut (6 range shapes), overall shapes (6 shapes), 6 ready-made presets, amount control, stacking, reversible. | Shared `eq_shapes.json` / `eq_shapes.py` live on Desktop (`beta.2`) and Android (`EqShapesCard`, `beta.5`). | **done** (`beta.2` / `beta.5`); replaced by the new EQ tab (step 3 at the top) |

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
