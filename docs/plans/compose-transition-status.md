# Compose transition: full log and finish roadmap

Last updated: 2026-12-22. **`v9.2.0-beta.5` is published on `origin/beta` (`f246c45`, changelog synced at `37ba6e5`), with Compose Phases 1–7 complete, Phase 8 packaging/CI prep done, Android `Sm*` visual unification done, and Find Similar overhauled across all three UIs.** Qt6 remains shipping until explicit user sign-off.

This document has two parts:
- **Part A, the log:** everything done since 9.2.0-beta.1. That covers every commit, image, prototype, demo, decision and parked item.
- **Part B, the finish roadmap:** everything left until the Compose app replaces the Qt app, broken down to single tasks.

Read `docs/plans/next.md` → "PICK UP HERE" first. It points back here.

---

# Part A: the log

## A1. Where the branches stand

As of 2026-12-22. Since then `9.1.1` and `9.1.2` stable were published; current state: `docs/plans/roadmap.md`.

| Ref | Commit | What it is |
|---|---|---|
| `origin/main` | `f411da2` | 9.1.0 stable (2026-12-15) |
| `origin/beta` | `37ba6e5` | `v9.2.0-beta.5` published pre-release (`f246c45`, 7 signed assets) + full `9.2.0` beta changelog (`37ba6e5`) |
| local `beta` | commit of this doc | `origin/beta` + 2026-12-22 hand-off & roadmap updates |
| local `compose-transition` | `6f6c9d8` | Already fast-forwarded into `beta` |

- Git identity for commits: `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`.
- Never push without the user's say-so.

## A2. Every commit since 9.2.0-beta.1 (oldest first)

### Fit EQ and roadmap (on beta)
| Commit | What |
|---|---|
| `e857485` | Roadmap: merged tiers and target list (Claude + Antigravity plans, the user's 2026-12-19 list) → `docs/plans/roadmap.md` |
| `92a31b8` | Fit EQ only offers a device that is connected right now. Bluetooth checks the WinRT connected state. A quiet presence refresh runs every 5 s while Device EQ is hidden. Android `BtPresence`. |
| `6ff0eae` | Device lock: a device greys out the settings it fixes and sets them to suit it. Leaving the device restores the user's own values (the "wish"). Profiles save the wish. |
| `693aca0` | Review fixes for the two commits above: wish replaced while capped; unknown ≠ off; WinRT cache kept; Android poll never auto-reads; `_shut` guard; minimised skip. |
| `d71a523` | Re-review fixes: the user's own pick is kept; Android proxy leak closed; a stale "connected" ages out after 30 s. |
| `02c6348` | Roadmap: Reference design 1 is the visual target |
| `4b0bafb` | Tests: listing stubs accept the new arguments |
| `014ed56` | Hand-off notes (Fit EQ, Reference design 1) |
| `0da1979` | Tests: live-look grabs also stub the presence scan |

### Compose phase 0/1: decision, plan, scaffolding, trial
| Commit | What |
|---|---|
| `c944e01` | Compose Multiplatform transition design (`docs/superpowers/specs/2026-12-19-compose-transition-design.md`), the roadmap decision T1.1, Reference design 2 |
| `1f6a0ba` | Phase 1 plan (`docs/superpowers/plans/2026-12-19-compose-phase1.md`) and the Android code audit (`docs/plans/compose-phase1-audit.md`: 89 files, 33 SHARE / 43 SPLIT / 13 ANDROID) |
| `0636d9d` | Task 1: `:shared` (KMP: Android + `jvm("desktop")`) and `:desktop` modules. Kotlin 2.4.21, CMP 1.12.2, AGP 9.5.1. |
| `0331588` | Task 2: theme and chart core moved into `:shared` |
| `7e6d5cf` | Task 3: shared `Engine` over `EngineBridge`; `ChaquopyBridge` (Android) and `SidecarBridge` (desktop); Python sidecar `squigmatch_mobile/sidecar.py` (JSON lines, 32-thread pool, fd 1 protected, `os._exit` on EOF, `--home`) |
| `10782f1` | Task 3 fixes: Python None → "null", per-function timeouts with a ping before kill, restart signal, sidecar hardening |
| `0bc29c0` | Task 4: desktop Match window in Reference design 2 on the real engine (the go/no-go trial) |
| `49deab8` | Phase 1 fix wave: ordered restart recovery, 60 s replayed start, lock-free close, hung-ping recursion, api deps, bundled data in `:shared`, JVM memory flags (`-Xmx512m -XX:+UseG1GC -XX:G1PeriodicGCInterval=15000`) |

### Compose phase 2: shared design system
| Commit | What |
|---|---|
| `8952a10` | Phase 2 plan (`docs/superpowers/plans/2026-12-19-compose-phase2.md`) |
| `4b92e58` | DX12 memory: Skia GPU resource cache capped at 64 MB (`GpuCache.kt`, reflection on Skiko 0.150.2, fail-safe). The memory plateau went from ~700 MB to ~330 MB. |
| `ce7e55f` | `:shared` packages renamed to `app.squigmatch.shared.*` |
| `c996d71` | Compare/device/browse/preset DTOs and parsers moved into `:shared` |
| `2bf5e2e` | Icons (`compose.materialIconsExtended`) and fonts |
| `2fd2285` | Theme engine rules plus Reference design 2 tokens and components (`SmButton`, `SmSegmented`, `SmSwitch`, `SmNumberField`, `SmSlider`, `SmKnob`, `SmChip`, `SmPane`, `SmStepHeader`, `SmBackdrop`); design gallery |
| `06dbf82` | Task 4 fixes: number-field commit, glass legibility, light-fill outlines, accessibility semantics, hit targets |
| `8d4a798` | Desktop window chrome: own JNA (5.17.0, Apache-2.0) window procedure; custom title bar; native snap, resize and hit-testing; Mica |
| `8bec56e` | Plan: EQ presets and shape adjusters (`docs/plans/eq-shapes.md`, roadmap T2.5) |
| `5f7fc48` | Desktop Match on the design system |
| `766bf66` | Android Match screen and Fit card on the shared design system |
| `aa899d5` | Phase 2 fix wave: steps recorded only on success (no double replay); TRACKMOUSEEVENT cbSize 24; NCDESTROY-only map removal; subclass race; Mica Alt default + 0.85 title-bar surface + legibility test; measured Android bar padding |

### Compose phase 3: Match parity (branch `compose-transition`)
| Commit | What |
|---|---|
| `4d534ca` | Phase 3 plan (`docs/superpowers/plans/2026-12-19-compose-phase3.md`) |
| `1660875` | Task 1: platform services in `app.squigmatch.shared.platform`: SettingsStore/SettingsFiles, suspend FilePicker, Clipboard, Sharer, UrlOpener, PlatformServices, LocalPlatformServices; Android and desktop implementations. Prefs-key inventory test. |
| `667946e` | Task 2: shared `MatchViewModel` at parity with Android's MainViewModel. Profiles and defaults use the same `squigmatch_settings` keys. Injected `ReplayPolicy` (None on Android). One-shot hand-off events. FitLogic, FlowLogic and AppSettings moved to `:shared`. |
| `f6ab0db` | Task 2 fix 1: one fair lock for state calls; `OpenResult`/`SaveResult` picker results; one SettingsRepository per process; lossless message channels; defaults before index load; and more |
| `59056a8` | Task 2 fix 2: additive calls (stack) never cancelled; the fit runs outside the lock with a generation check; desktop settings written off the window thread (daemon writer, flushed on close and shutdown) |
| `cd67153` | Task 2 fix 3: per-fit token and poll job, so a fit overtaken by a restart can't touch the newer fit |
| `3f86957` | Task 3: Android Match on the shared view model; Match composables moved into `:shared` `app.squigmatch.shared.match.ui`; Android-only pieces (Haze, A/B, rig converter, Send) as slots; MainViewModel slimmed down |
| `ffc5f6e` | Task 3 fix 1: view-model scope cancelled on clear; picker result delivered across Activity recreation (process-scoped pending holder); exports in the view model's scope; one direct collector per channel; test-helper race (flaky tests) fixed |
| `ad3ae29` | Task 3 fix 2: one scope per view model; `detach` only for the live Activity; dialog focus inside the dialog; application-context IO |
| `3e10ed9` | Task 4 fix round 1 (partial, paused): hero band (SideBlock split into SideTop + SideMore; phone path unchanged), keyboard (Escape/Enter), target-curve centred panel in Wide, disabled "Edit in editor" (Phase 5) and "Save as preset" (Phase 7), converter Load/Remove, per-kind messages, message timer, CannedBridge `[]`, hp fixture, unrouted events message, BrowsePanel padding + Close. 590 tests. |
| `db58129` | Task 4 fix round 1 (resumed): one-row output bar, Black without Mica (true #000 base), PrintWindow grabs |
| `eec41db` | Task 5: Sm bottom bar (`SmBottomBar`, phone.html order), Material colour bridge (`SmTokens.bridge()`) so the still-Material tabs take the Sm colours, task 4 carry-ins |
| `4e6119c` | Task 5 fix 1: legible bridge (primary/error/inverse roles, every role the app reads), true inverse snackbar, label-in-name, bar selectableGroup |
| `1f8703c` | Untrack a git-ignored workspace report committed by mistake |
| `d4f0e94` | Task 5 fix 2: real Glass composite contrast test (caught 26 failing pairs), glass-legible Material text |
| `f821a25` | Task 6: memory drift fixed. Cause: the chart re-eased every 200 ms preview tick and redrew every path per frame (Skia/D3D). Fix: `ResponseChart(animate = !vm.fitting)` |
| `5ff615c` | Phase 3 final fix wave: target search with a curve loaded (Critical parity loss), stale notice/error on desktop, index retry ("Try again"), fullscreen chart no-animate during a fit, "Fitted in N s" back, deterministic tests |
| `5053bd2` | Task 4: desktop on the shared screens (`MatchLayout.Wide`, `MatchWide.kt`, thin `MatchApp.kt`; `BrowseOverlay.kt` removed); Headphones tab; Library, Profiles, Import, Load converter (shared `ConverterFlow`), Export file/clipboard, brand filter, "No device" chip; APO/Send/Listen disabled ("Phase 7") |

### Phases 4–8, Match v2 polish, Neon review, Android unification, and `9.2.0-beta.2`–`beta.5`
| Commit | What |
|---|---|
| `9137113`, `6c5dae4`, `f7eb116`, `b2c78a7` | Hand-off checklists, visual sitrep (v2 board vs current build), decisions D1–D6 |
| `e24b075`, `68d76d2` | B4.0 + Match v2 polish: restart/reindex fixes, 20 kHz chart, numbered markers, legend/views/tiles, `Ctrl+K` search, Target curve toggle, 1440×900 fit, phone summary/sheet/bar |
| `dc8412a` | Phase 4: `squigmatch/similar.py` engine, shared Compare + Find similar (Wide & Narrow), typed Tilt, library browser |
| `f39f209` | Phase 5: `eq_shapes.json` / `eq_shapes.py`, shared EQ editor & interactive response chart (Wide & Narrow) |
| `6f35416` | Phase 6: desktop Device EQ sidecar bridge (`hw_desk_*`), shared Device UI (Wide & Narrow), live chip, Send/Edit live, export check |
| `0bf1928` | Phase 7: shared Presets library, desktop Settings/Appearance, `apo_desk_*`, `ab_desk_*`, all 6 desktop tabs live |
| `6f6c9d8`, `9da40bc` | BLE exception class-name fallback in `bt_windows.py`; `Release 9.2.0-beta.2` |
| `901fcc2`, `54ebddb` | JVM 17 target pin in `:shared`/`:desktop`, Temurin JDK 17 in `release.yml`, uncached `kotlin-tests` job, cached BLE services first; `Release 9.2.0-beta.3` |
| `cf059ef`, `11d8803`, `3f5e5c4` | Phase 8 prep (`SidecarBridge.findBundledSidecar`, `jpackage` `Msi`/`Exe`, `build_compose_desktop.py` ML/GUI excludes, saved startup look), duplicate `## [Unreleased]` fix; `Release 9.2.0-beta.4` (green on rerun `50936140549`) |
| `c4a4f00` | Neon review hardening & CI: frozen sidecar `__main__` import + clean exit/BLE pool teardown, `device_lock` before open in `hw_desk_*`, raw descriptor bytes in `hw_desk_probe`, `ab_desk_*` `AudioEngine`/`.is_playing`/mode mapping/locking, offline URL-quoted cache reads, JVM 17 on `:app`, deadlock-free `SidecarBridge`, device-switch guards, `previewJob` cancel, `tests.yml` `beta` trigger + `pytest` + `setup-java@v5`, MSI cleanup, flaky Qt `T0.3` fix |
| `0e2c208` | Batch 1–3: Find Similar overhaul (Entire/7 bands/Custom Hz, progress log + Stop, online fallback, kind auto-detect, `cs.loaded` fix, Qt6 `FindSimilarDialog`), Android `Sm*` visual unification (+ `EqShapesCard`, Presets refresh, Compare restored controls, `360dp`/Light fixes), Windows Qt6 & Compose Desktop polish (live APO/A-B in Editor & Fit bar, `Ctrl+K`, `Ctrl+1..6`, unified `SettingsRepository`, Glass/LibraryWindow fixes) |
| `f246c45`, `37ba6e5` | `Release 9.2.0-beta.5` (CI `50949914042` & `beta Tests` `50949914177` both 100% green); full `9.2.0` beta changelog update synced to GitHub Release notes |

## A3. Test counts (Kotlin, fresh XML, all green)

| Point | app | shared | desktop | Total |
|---|---|---|---|---|
| end of phase 1 (`0da1979`) | — | — | — | 387 |
| end of phase 2 (`aa899d5`) | 337 | 76 | 26 | 439 |
| phase 3 task 1 (`1660875`) | 344 | 85 | 26 | 455 |
| task 2 done (`cd67153`) | 300 | 227 | 26 | 553 (tests moved to shared) |
| task 3 done (`ad3ae29`) | 307 | 235 | 27 | 569 |
| task 4 (`5053bd2`) | 307 | 240 | 39 | 586 |
| task 4 fix 1, paused (`3e10ed9`) | 307 | 240 | 43 | 590 |
| task 5 done (`d4f0e94`) | 307 | 241 | 52 | 600 |
| task 6 (`f821a25`) | 307 | 242 | 52 | 601 |
| **phase 3 done (`5ff615c`), lead-verified 2026-12-20 23:00** | 307 | 256 | 54 | **617**, 0 failures, fresh XML, assembleDebug OK |
| phase 4–7 (`0bf1928`) | — | — | — | **633**, 0 failures |
| phase 8 prep (`cf059ef`) & Neon review (`c4a4f00`) | 307 | 269 | 60 | **636**, 0 failures, fresh XML, assembleDebug OK |
| **`v9.2.0-beta.5` (`0e2c208` / `f246c45`), 2026-12-22** | 307 | 270 | 60 | **637**, 0 failures, fresh XML, assembleDebug OK |

- Python (`v9.2.0-beta.5`): targeted pytest **198 passed, 80 skipped (subprocess), 0 failed**; full CI `test` (`pytest`), `test-single-file`, `engine-on-android-versions`, and `kotlin-tests` all green (`50949914177`).
- Release `v9.2.0-beta.5` (`50949914042`): `android` (`6m27s`), `windows` (`16m25s`, no `T0.3` flake), `publish` (`21s`).

## A4. Images, prototypes and demos (all in `.design/`, git-ignored, included in local backups)

To view the HTML prototypes, run the launch config `design-mockups` (`py -m http.server 8765` serving `.design/`) and open `http://localhost:8765/overhaul/`.

### Interactive prototypes (HTML; real engine data)
| File | What |
|---|---|
| `overhaul/index.html` | Round 1: A = Fluent/WinUI 3, B = Material 3 Expressive, C = Instrument |
| `overhaul/themes.html` | Round 1b: theme engine on A and C (Dark/Black/Light × 7 themes + Amber × Flat/Glass, legibility readout, light-signal split, curve-colour collisions) |
| `overhaul/hybrid.html` | Round 2: the A+C hybrid, approved ("hell yeah brother, this is it"); working copy |
| `overhaul/compare.html` | Round 3: Compare + Find similar (75 IEMs ranked against Blessing 2; real 8-band EQs for the top 25; `similar.js`) |
| `overhaul/device.html` | Round 4: Device EQ on the user's real KA15 slot memory (`device.js`) |
| `overhaul/phone.html` | Round 5: Android phone layout (four screens, glass action bar, five-tab bottom bar) |
| `overhaul/editor.html` | Round 6: EQ editor (live biquad maths, draggable bands, Knobs/Faders/Table) |
| `overhaul/eq-shapes.html` | The EQ presets and shape adjusters demo (T2.5): range boosts and cuts, V/strong V/W/L/tilt shapes, amount, stacking |
| `overhaul/reference-1/` | **Reference design 1**, frozen (self-contained copy of round 2). Do not edit. |
| `overhaul/reference-2/` | **Reference design 2**, frozen 2026-12-19 (match, compare, device, editor, phone, themes html + data/themes/chart/similar/device js). **This is the build target.** Do not edit. |
| Shared data | `overhaul/data.js`, `themes.js` (from `squigmatch/ui/themes.py generate_roles`), `chart.js`, `similar.js`, `device.js` |
| `overhaul/README.md` | Notes on every round |
| `antigravity/` | Copies of the Antigravity mockups (`option3_compose_desktop_mockup.html`, `option4_tauri_web_mockup.html`, `squigmatch_rev2_full_windows_mockup.html`) and `options-analysis.md` |
| Older (2026-12-01) | `settings-device.png`, `editor-graph.png`, `device-chooser.png`, `preset-library.png`, `editor-full.png` |

### Build screenshots (Compose; produced by workers, checked by the lead)
| Folder | Files | What they show |
|---|---|---|
| `overhaul/phase1/` | `desktop-trial.png`, `desktop-trial-860.png`, `desktop-real-window.png` | The phase 1 go/no-go desktop window on the real engine |
| `overhaul/phase2/` | `gallery-*.png` (dark/light/black × flat/glass, amber, mono, high contrast, phone) | The design-system gallery for every theme rule |
| | `chrome-real-window.png`, `match-real-window.png`, `match-mica.png`, `match-mica-alt.png` | Desktop window chrome and Mica / Mica Alt |
| | `android-{dark-glass,light-flat,black}-{top,top-end,fit}.png` | Android Match on the design system (re-rendered 2026-12-20 00:18 by task 4) |
| `overhaul/phase3/` | `match-{dark-glass,light-flat,black}-{0..3}.png` | Phone (390×844): the real shared MatchScreen over real view models with a canned engine |
| | `desktop-{dark-glass,light-flat,black}-{iem,headphones}.png` | Offscreen desktop renders of the Wide layout |
| | `desktop-overlay-{library,profiles,target-curves}.png` | Browse/Library panel, Profiles dialog, target-curve picker (the picker is still a bottom sheet; being fixed) |
| | `real-*.png` | **None exist at the pause.** The worker deleted the pre-hero-band grabs to retake them. The two Light+Flat retakes captured a *different app's window*, so the lead deleted them: `capture.ps1` uses `SetForegroundWindow` + `CopyFromScreen`, and Windows' foreground lock stops the app coming to the front. Fix the script before re-grabbing (B3.1). Scripts saved in `.superpowers/sdd/2026-12-19-compose-phase3/scripts/` (`capture.ps1`, `runall.ps1`). |

### Review packages and briefs (`.superpowers/sdd/`, git-ignored)
- Phase 1: `.superpowers/sdd/2026-12-19-compose-phase1/`.
- Phase 2: `.superpowers/sdd/2026-12-19-compose-phase2/`.
- Phase 3: `.superpowers/sdd/2026-12-19-compose-phase3/`. Contents:
  - `progress.md` (the ledger, every ruling);
  - `task-{1..6}-brief.md`;
  - `task-{1..4}-report.md` (each worker's full report, with feature maps and fix-round sections);
  - `task-2-fix-{1,2}.md`, `task-3-fix-1.md`, `task-4-fix-1.md` (the fix lists);
  - `review-*.diff` (every review package).

## A5. Decisions and rulings (who decided)

**The user decided:**
- Compose Multiplatform is the technology.
- Reference design 2 is the target.
- The renderer is DX12.
- Work is done by cheap workers, with Opus managing and checking, and Antigravity reviewing later.
- EQ shapes are planned for phase 5.

**The lead decided (each can be changed):**
- Desktop Glass is tint-only (no Haze blur, about 100 MB less idle memory). Android keeps Haze.
- Mica Alt is the default, with a 0.85 title-bar surface.
- Icons come from `materialIconsExtended`.
- Phase 3, task 2:
  - There is one view model per kind.
  - Start-up defaults now apply to both kinds. Before, they applied only to the first.
  - State calls go through one fair lock, and the fit runs outside it.
  - A replacing call drops a queued stack add on that side.
  - Index status text: "N IEMs ready. Search below." (restored).
- Phase 3, task 3: there were no shared Match screens, so Android's screens were moved into `:shared`, with platform slots.
- Phase 3, task 4:
  - Kind "hp" in the plan means engine kind "headphone".
  - **The Reference design 2 hero band is built now** (the user wants matching front and centre).
  - The target-curve picker is a centred panel on desktop.
  - The missing desktop destinations are shown disabled ("Edit in editor" says Phase 5; "Save as preset" says Phase 7).
  - Compare stays hidden.
- Progress indicators are plain Material on the phone: the shared Material3 has no `LoadingIndicator` or wavy indicators.

## A6. Where it stands now (phase 3 complete)

- All six phase 3 tasks were done and reviewed (Opus per task). The whole-phase Opus review gave GO WITH CONDITIONS. One fix wave followed, then a scoped re-review: **GO**.
- **Lead verification (2026-12-20 23:00):**
  - full Gradle check: 617 tests, 0 failures, fresh XML, APK built;
  - no Python changed in phase 3;
  - real desktop window launched once in demo mode: real engine, fit in 3.7 s, hero band, one-row output bar; its processes stopped by their own PIDs.
- **Memory:** fit 20 → 60 went from +6.5–7.9% to −1.7%, and +3.6% with both kinds started. The pass mark was 5%.
- **The 2026-12-20 grab-script incident:** the old CopyFromScreen grab captured another app's window. Fixed with PrintWindow; every grab is now opened before it is kept.
- The SDD workspace `.superpowers/sdd/2026-12-19-compose-phase3/` is **kept** (the user asked for everything to be logged): ledger, briefs, reports, fix lists, review packages, memory-run logs (`task-6-logs/`), scripts (`scripts/`).

## A7. Parked items (not lost; each has a home in Part B)

| Item | Where it goes |
|---|---|
| Compare keeps its own Material `BrowseScreen`/`CurveList`, which duplicate the shared ones | Phase 4 |
| "Rig hp" / "(hp)" engine copy; should read e.g. "Other rig" on both platforms | Phase 7 (copy pass) |
| FullscreenChart top row may squeeze at 390 dp | Device check (B-U) |
| Haze, pickers across rotation, dialog focus, late write after rotation: unit-tested only | Device check (B-U) |
| Snap-layouts flyout on hover over maximise | User check (B-U) |
| Multi-monitor DPI | Phase 8 |
| Memory drift (~0.5 MB/fit after fit 20, a step at fits 10–20) | Phase 3 task 6 |
| Android Save/backup unthemed boxes (T1.6) | Phase 7 |
| Android Kotlin tests in CI | Phase 8 (T1.5) |
| Desktop restart notice is cleared by the call that discovered the restart, so the user barely sees it. Clear only on a successful fit or a later call, plus a timeout | Phase 4, B4.0 |
| A failed restart replay leaves Re-index disabled on desktop (set `indexFailed`) | Phase 4, B4.0 |
| Light mode: filled Material buttons on the not-yet-migrated tabs are darker than the Sm accent | Phases 4–7, as each tab moves to Sm buttons |
| Android GlassCard values (styles.json) are not in the contrast test | Device check (B-U) |
| T1.6: the "Save/backup" boxes are assumed to be the Device EQ saved-presets/backup area (now themed). Confirm with the user | B-U |
| Theme editor swatches now show the bridged roles, not the raw seed roles | Device check (B-U) |
| A picker result is lost if Android kills the process during the picker (documented) | Accepted for beta |
| "Fitted in N s" now also shows on Android (a deliberate addition, not parity) | Done |

---

# Part B: the finish roadmap

Written at the end of phase 3. Phases 4 to 7 are since done (A2); what is still open is in `roadmap.md`.

Conventions for every step:
- Sonnet implements; Haiku only for pure transcription; Opus reviews.
- Use the SDD skill scripts for briefs and review packages:
  the `scripts` folder of the subagent-driven-development skill.
- Every worker brief includes these rules:
  - stop only its own PIDs, never kill by name;
  - never touch a real device;
  - don't change the default renderer;
  - the commit identity above;
  - never push.
- **Gradle check** (from `android/`):
  `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q --no-build-cache cleanTestDebugUnitTest testDebugUnitTest :shared:desktopTest :desktop:desktopTest assembleDebug`.
  Count tests from the fresh XML in `app/build/test-results/testDebugUnitTest`, `shared/build/test-results/desktopTest` and `desktop/build/test-results/desktopTest`, and check the timestamps.
- **Python check** (if Python changed): `QT_QPA_PLATFORM=offscreen py -3.10 -m pytest -q -p no:cacheprovider tests` and `py -3.10 packaging/test_single_file.py`.
- After each working revision: commit, then `py -3.10 tools/backup_local.py` (use `--builds` after copying binaries to `dist/new`).

## B3. Phase 3 (Match parity): DONE 2026-12-20. Kept for the record; see A6.

### 3.1 Finish task 4 fix round 1
Items 1–13 are done in `3e10ed9` (see A6). Left to do:
1. **Fix the capture script** (`.superpowers/sdd/2026-12-19-compose-phase3/scripts/capture.ps1`):
   - Grab with `PrintWindow(hwnd, hdc, PW_RENDERFULLCONTENT=2)` instead of `CopyFromScreen`. It works when the window is covered; check it renders Mica and DX12 content.
   - Or, before saving, check `GetForegroundWindow() == hwnd` and refuse otherwise.
   - Crop to `DWMWA_EXTENDED_FRAME_BOUNDS` (item 15).
   - **Every grab must be looked at before it is kept.** A grab of the wrong window can capture private content from other apps.
2. **Item 14:** grab Black (Glass and Flat) and sample the pane and background pixels. Black must be true black surfaces, per the spec's flat/glass × dark/black/light. If Black+Glass over Mica looks like Dark+Glass, decide whether Black disables the Mica wash.
3. **Output bar wrap at 1440 px:** fit the output bar on one row at 1440 px. For example, put Export formats in a segmented control or a menu button, or group the disabled placeholders into one "More (coming)" area. They must stay visible, since the spec says no buried settings: choose a compact layout, not hiding.
4. **Re-grab** the real window:
   - Dark+Glass/Mica, Light+Flat, Black+Glass, Black+Flat × IEM/Headphones, each with a fit showing;
   - plus the overlays (Library, Profiles, Target curves) re-rendered after the hero band;
   - and the phone PNGs re-rendered.
5. **The lead looks** at every grab against `reference-2/match.html`: the hero band, 10 dp pane padding, nothing clipped at 1440×900, Variant reachable, contrast.
6. Scoped Opus re-review of `5053bd2..HEAD` against `task-4-fix-1.md`. Further fix rounds only for Critical or Important findings.
7. Ledger: `Task 4: complete (...)`.

### 3.2 Task 5: Android visual completion for the Match tab
Brief: `.superpowers/sdd/2026-12-19-compose-phase3/task-5-brief.md`.
1. Restyle the Material pieces still left on Match onto Sm components:
   - the Browse screen (Android side);
   - the curve sheets and dialogs;
   - ExportActions;
   - the profile and settings pieces opened from Match.
   Much of this already moved in task 3; first inventory what is still Material.
2. Restyle the bottom navigation bar to match `reference-2/phone.html`.
3. Decide the seam with the other tabs, which are still Material. Recommended: map the Sm tokens onto Material colour roles app-wide as a bridge. This would also fix T1.6 (the unthemed Save/backup boxes) if those boxes take Material roles. Report the decision.
4. Render tests at 390×844 in Dark+Glass, Light+Flat and Black, including the bottom bar and one other tab (to show the seam). PNGs go in `.design/overhaul/phase3/`; the lead looks at them.
5. Opus task review, then a fix round.

### 3.3 Task 6: memory drift
Brief: `task-6-brief.md`.
1. Desktop: run 60 fits in a script (live preview included), logging RSS, working set and private bytes every 5 fits.
2. Take `jcmd <pid> GC.class_histogram` at fit 20 and fit 40, and diff them. Run with `-XX:NativeMemoryTracking=summary` and diff `jcmd VM.native_memory` between the same points.
3. If the growth is ours (caches, chart paths, listeners, view-model state), fix it. If it's Skiko or the driver, write it up with the evidence.
4. **Pass mark:** within 5% from fit 20 to fit 60. Repeat with Mica on, and with the Headphones view model also started.
5. The worker stops only its own java/python PIDs.

### 3.4 Whole-phase review and merge
1. Opus final review of `aa899d5..HEAD` (the whole phase), using the plan's Review focus 1–5. Check Android parity again end to end, and desktop parity against the Qt workspace's Match feature list.
2. **One** fix wave, then a scoped re-review.
3. **Lead verification:**
   - the full Gradle check, counting the XML;
   - Python full suite plus single-file if any Python changed;
   - launch the real desktop window once (stop it by PID) and check: index, search, load, fit, export, Headphones tab, restart replay (kill the sidecar by its PID, then check the state comes back);
   - `assembleDebug` APK built.
4. Fast-forward `beta` to `compose-transition`. **Don't push.**
5. Backup: copy the desktop distribution and APK to `dist/new` if built, then `py -3.10 tools/backup_local.py --builds`.
6. Update the ledger, `docs/plans/next.md`, this file and memory (`in-flight-work.md`).
7. Tell the user what to check on the phone and desktop (list B-U).

## B3.5 Qt Match features with no Compose home yet (assigned; from the phase 3 final review)
The spec says phase 3 means "full feature parity with the Qt workspace and the Android Match screen". These Qt-workspace Match features (`squigmatch/ui/`) are not in Compose yet. Each one is assigned below, so none is left implied:

| Qt feature | Phase | Note |
|---|---|---|
| Editable PEQ filter table in the result (`_on_table_edited`) | 5 (EQ editor) | Editing filters belongs to the shared editor; Match's table stays read-only until then, with an "Edit EQ" hand-off |
| Device PEQ export: per-device problem check (`_export_device`) | 6 (Device EQ) | Needs the device catalogue on desktop |
| Push to Equalizer APO | 7 | Placeholder "Phase 7" today |
| Send to device | 6 | Placeholder today; goes live with desktop transports |
| Audio preview / A/B (signal and file choice) | 7 | Placeholder "Listen" today; Android has A/B already |
| Standalone Library window (Qt) | 7 | Compose has the Library overlay; decide in phase 7 whether a separate window is still wanted (ask the user) |
| Max out showing the effective limits | 3 (check in B3.4 verification) | `FitCard:213` may already cover it; confirm on the real window |
| Start-up defaults and Appearance settings on desktop (no Settings screen; `onSettings = null`) | 7 | Settings/Appearance screens |

## B4. Phase 4: Compare + Find similar
**Visual gap to the v2 board:** the full comparison (every difference, its cause and the fix) is in `docs/plans/handoff-2026-12-20.md` §7, with the side-by-side page `.design/overhaul/sitrep-v2-vs-current.html`. The resulting **Match v2 polish** task (P1–P15) runs after B4.0 and before Compare, once the user answers D1–D6.

**B4.0 First, the phase 3 leftovers and setup (one small task):**
1. Desktop restart notice: clear it only on a successful fit, or on a call started after the notice (stamp a generation), plus a timeout in MatchApp.
2. Set `indexFailed = true` when the restart replay fails, so Re-index works.
3. Set up real-screen render tests for :app (Robolectric native graphics + Roborazzi + compose-ui-test), so Compare, Device and Settings render as the real screens rather than stand-ins (phase 3 review recommendation).
4. Optional: close the theoretical race in MatchViewModelFix3Test, by waiting for the first fit's completion.

Visual target: `reference-2/compare.html`. Data reference: `similar.js`.
1. **Plan:** write `docs/superpowers/plans/<date>-compose-phase4.md` from the spec plus roadmap T2.1. Pre-flight conflict scan.
2. **Engine (Python, shared):** `find_similar(curve_id, n=25, rig_policy)` in `squigmatch_mobile/bridge.py`.
   - **Ranking:** level-matched RMS difference over 20 Hz–10 kHz, treble counting half (as in the mockup). Same rig only, or 711↔5128 compensated (decide in the plan; the mockup used same-rig). Precompute curves on a common grid for speed.
   - **Fit:** fit each of the top N to the source (8 bands, as in the mockup) and return the EQ per result.
   - Python tests: deterministic ranking on fixtures; timing budget, e.g. 25 fits under X s on the desktop sidecar; per-function timeout in the sidecar.
3. **Shared `CompareViewModel`:** port Android's Compare logic, as was done for Match:
   - stack of curves, reference targets kept apart;
   - squig tilts (tilt, bass, treble, ear gain), typed numbers too (fixes T3.3);
   - Use as source / target hand-off to Match;
   - Find similar list (up to 25), 1–10 shown on the graph, each with its EQ.
4. **Shared Compare screens** (Wide and Narrow). Retire Compare's own Material `BrowseScreen`/`CurveList` in `:app`; use the shared `BrowseScreen`/`TargetCurveList` (parked item). This adds the library browser to Windows Compare (fixes T3.4).
5. Android onto the shared Compare; desktop Compare tab enabled. Match's Compare hand-off button goes live on desktop.
6. Render tests plus real-window grabs; feature map against Android Compare and Qt Compare.
7. Task reviews, final review, fix wave, lead verification, merge to beta, backup.

## B5. Phase 5: EQ editor (+ EQ shapes T2.5)
Visual target: `reference-2/editor.html`. EQ shapes: `docs/plans/eq-shapes.md` and `eq-shapes.html`.
1. Plan from the spec plus the eq-shapes plan.
2. **Shared `EditorViewModel`:** bands (add/remove fill order 20, 32, 63 … 16k; remove the last), filter types, preamp, colour schemes (Sunrise default, Randomise), import/export (all formats), undo.
3. **Shared editor screens:** draggable graph handles, Knobs, Faders and Table views. Android's denser knobs stay stable while scrolling; graph pinned on phone.
4. **EQ shapes:** range boosts and cuts (sub-bass, bass, male/female vocals, treble, air, each reversible), shapes (V, strong V, W, L, tilts), an amount control, stacking, a default presets list. Each can be edited, exported or sent (send goes live in phases 6/7).
5. Match's "Edit in editor" hand-off goes live on desktop (remove the "Phase 5" placeholder).
6. Tests, render and grabs, reviews, merge, backup.

## B6. Phase 6: Device EQ
Visual target: `reference-2/device.html` (the user's KA15 slots in `device.js`).
1. Plan. **Hard rule:** no worker sends anything to a real device without the user's explicit go-ahead for that session. Never write to the Moondrop earbuds.
2. **Desktop:** Device EQ through the sidecar's existing Python transports (HID, WinRT Bluetooth, GAIA). Expose discovery, presence, read, write and slots via the bridge. Per-function timeouts. Presence refresh as in `92a31b8`.
3. Android keeps its Kotlin transports; shared `DeviceViewModel` and screens.
4. Match: the device chip shows the real device; the device lock comes from it; Send to device goes live (remove the placeholder); `autoWriteKey` semantics as on Android.
5. **Hardware checks by the user** (list B-U): KA15, BTR17, Retro Nano, Melody, TE-C.
6. Reviews, merge, backup.

## B7. Phase 7: everything else
1. Presets library (Save as preset goes live), Settings, Appearance (the theme gallery: Flat/Glass × Dark/Black/Light, themes, Make your own), updates (signed, Ed25519; never regenerate keys), Equalizer APO push (desktop), A/B listening (desktop Listen goes live; Android already has it).
2. The copy pass: "Rig hp" → e.g. "Other rig", sentence case everywhere, every tooltip.
3. Android T1.6 Save/backup boxes (if not already fixed by the 3.2 bridge).
4. T3.1 (the sticky header subsection) and T3.2 (true Black and graph accents following the theme) re-checked in Compose.
5. Remove every "Phase N" placeholder; check none remain (grep for `PHASE7` and similar).
6. Reviews, merge, backup.

## B8. Phase 8: packaging and switch-over (needs the user's sign-off)
1. **Desktop package:** jpackage (or the existing installer) plus the bundled Python sidecar runtime. Measure installer size and cold start against the phase 1 go/no-go numbers.
2. **Signed updates:** the existing Ed25519 update key (never print, read or copy key files; CI secrets already exist). Android signing key unchanged.
3. **CI:** build the Compose desktop app; run the Kotlin unit tests (uncached Gradle) in `tests.yml` (T1.5, the user's saved-for-later item); keep the Python and single-file jobs until retirement.
4. Multi-monitor DPI and HWND recreation checks for the window chrome.
5. **Switch-over:** the Compose app becomes the Windows app. Retire the Qt UI once the user signs off parity. Retire the one-file `SquigMatch.py` GUI (**ask the user first**; the CLI stays).
6. Release through `packaging/release.py cut X --push` (beta first) on the user's say-so.
7. Antigravity's review pass (the user runs it) with these docs as the brief.

## B-U. Checks only the user can do (collected)
- **Desktop:**
  - hover over maximise with a real mouse for the snap-layouts flyout;
  - drag across monitors with different DPI;
  - sleep/resume with the app open (the sidecar should survive).
- **Phone** (install `dist/new` APK after the phase 3 merge):
  - Haze glass on the Fit bar;
  - import a file, rotate while the picker is open, finish the pick;
  - export: save, rotate mid-save;
  - the Save as preset dialog (focus, keyboard Done);
  - full-screen chart top row at phone width;
  - TalkBack on the dialogs.
- **Fit EQ hardware (from 2026-12-19, still open):**
  - BTR17 switched off → not shown as connected;
  - KA15 plugged in → bands above 10 greyed, Max boost/cut/Q locked;
  - switching away → own values back.
- **Waiting on the user:**
  - TWS datasheet (T2.2);
  - Moondrop Mirage: does the MOONDROP app show custom PEQ? (T2.3);
  - push beta / cut 9.2.0-beta.2: the user decides when.

## B-X. Non-Compose items still open
- T0.3: the flaky Qt test `test_make_your_own_opens_no_stray_windows` (about 1 in 5). Lapses when Qt is retired.
- T2.4: Bluetooth LE mode, combo dongles, Retro Nano BLE. Needs hardware.
- T3.6: DAC icons, photos or stencils (the user decides).
- T3.7: a code shakedown and an outside structure review.
- T4.1: Rust core (gated); T4.2: macOS/Linux builds (nearly free after phase 8).
