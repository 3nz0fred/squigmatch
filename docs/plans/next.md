# Work in progress (hand-off notes)

Last updated: 2026-12-06. **Source is private (origin = 3nz0fred/squigmatch-src); public repo = binaries only.** Branch: `beta` (last PUBLISHED: 9.1.0-beta.3; beta.4 tagged privately, never published). `main` = 9.0.5 (Latest).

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

## IN FLIGHT at the 2026-12-06 wrap-up (resume here)
Everything is committed on `beta` and pushed to `origin` (PRIVATE `3nz0fred/squigmatch-src`). No unmerged agent
branches matter (all merged; leftover `worktree-agent-*` branches can be deleted). `main` = 9.0.5.

### 1. CI hang at exit blocks the next release (the ONLY blocker)
- `release.yml` on the private repo fails in "Run the tests" (Windows runner, `python -m unittest discover`). 2-3
  GUI tests that create a MainWindow in a subprocess hang at interpreter exit. It never happens locally. The
  failing tests vary each run, e.g. `test_eq_editor` colour schemes / push to APO, `test_device_tab`, and
  `test_hardening_core` load_fit.
- The thread dumps (faulthandler, now in `tests/test_audio_and_ui._run_qt_script`, 150 s) show the main thread in
  `concurrent.futures.thread._python_exit` (threading._shutdown). GUI `Task` QThreads are still running
  `squig.build_index` / `target_curves.build_index` (the startup index downloads), some blocked in
  `ThreadPoolExecutor.submit` / `Thread.start`.
- Fix 1 (done, commit "Fix a hang at exit"): `tasks.py` imports `concurrent.futures.thread` first, so
  `end_all_tasks` runs before `_python_exit`. A test checks the order. It **did not cure CI**: the tasks are
  still alive after `end_all_tasks` (request_stop, then terminate()).
- Diagnostic run in flight: dry run `gh run view 47605584754 -R 3nz0fred/squigmatch-src --log-failed`. The
  tests set `SQUIGMATCH_EXIT_DEBUG=1`, so `[exit] ...` lines in stderr show how many tasks `end_all_tasks` saw
  and whether `terminate()` worked. Read them first.
- Likely real fixes, pick by the log:
  (a) make the startup index downloads stop cooperatively, using a stop flag checked between requests plus
      `executor.shutdown(cancel_futures=True)`;
  (b) the downloads use their own daemon-thread pool instead of concurrent.futures, so `_python_exit` never
      joins them;
  (c) `_live` is a WeakSet: check that running tasks really stay in it.
  This is a real-user bug too: closing the app mid-download can hang or crash under PySide6. Once fixed, remove
  the debug env and keep faulthandler.
- Then cut **9.1.0-beta.5** (`py -3.10 packaging/release.py cut 9.1.0-beta.5 --push`). beta.4 was tagged
  privately but never published, because its tests failed. beta.5 is the first freeware version.
- After it publishes, check the public release page `gh release view v9.1.0-beta.5 -R 3nz0fred/squigmatch`.
  Assets must be exactly: SquigMatch-Setup.exe, SquigMatch.exe, squigmatch-cli.exe, SquigMatch.apk,
  SHA256SUMS(.sig). There must be no SquigMatch.py.

### 2. GitHub binaries-only: status
- Done:
  - PySide6 instead of PyQt6 (merged 451d9d1; LGPL notes in THIRD_PARTY_NOTICES.md).
  - CI publishes to public. `release.yml` and `devices.yml` use the secret `PUBLIC_RELEASE_TOKEN` (the user's
    fine-grained PAT: Contents RW on the public repo only) with `-R 3nz0fred/squigmatch`. SquigMatch.py is no
    longer published.
  - The private repo has the secrets PUBLIC_RELEASE_TOKEN, UPDATE_SIGNING_KEY, ANDROID_KEYSTORE_B64 and
    ANDROID_KEYSTORE_PASSWORD (set by the user 2026-12-06), and Actions are ENABLED there.
  - `release.py`: the changelog link is now `/releases`, and the "building" message points at the private
    Actions.
  - Licence (the user chose freeware): new LICENSE from 9.1.0-beta.5 (earlier versions stay MIT). The about
    screens (Windows settings_window, Android SettingsScreen), README Licence section and CHANGELOG are updated.
    The LICENSE text is Claude's draft, not reviewed by a lawyer.
  - The public-repo README is ready at `packaging/public-repo/README.md`.
- Still to do:
  - **(d) Wipe the public repo's source. ASK THE USER RIGHT BEFORE; it is destructive and irreversible.** Only
    do it after beta.5 has published correctly.
  - Plan for (d):
    - Make an orphan commit with README.md (from packaging/public-repo), LICENSE and THIRD_PARTY_NOTICES.md.
    - `git config --unset remote.public.pushurl`, force-push it as public `main`, delete public `beta` and
      every other branch, then re-set the pushurl block.
    - Tags on public: releases need their tags. Existing tags point at old source commits, so their "Source
      code" zips stay downloadable. Decide with the user whether to recreate the tags on the orphan commit.
      That means deleting and re-creating each release, which would break updaters mid-way, so think hard.
      The alternative is to accept that old MIT source stays reachable through old tags; it was already MIT
      anyway.
  - The SquigMatch.py users' updater gets no new asset. That's expected; say so in the release notes.

### 3. Device work done this session (all merged, pushed)
- **Catalogue v2** (`devices/catalogue-v2.json`, schema 2, 21 DACs from the user's "dac notes.txt" list): it is
  **signed and PUBLISHED** on the public repo's `devices` release (verified: signature OK with the app key, 21
  entries). Re-publish with `gh workflow run devices.yml -R 3nz0fred/squigmatch-src --ref beta`. It also runs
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
  - Micro and Echo-A: HS emulated as LS plus pre-gain (quirk `hs_via_ls_preamp`). Untested on hardware, and
    the fitter doesn't know about it (a write with an HS boost is refused unless the pre-gain allows it).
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
