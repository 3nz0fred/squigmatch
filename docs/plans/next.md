# Work in progress (hand-off notes)

Last updated: 2026-12-05 (late). **Source is now private: see 'GitHub: binaries only' below.** Branch: `beta` (published as 9.1.0-beta.3, a GitHub pre-release; beta.2 was tagged but its Android build failed, so it was never published). `main` = 9.0.5 (Latest).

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
   - target curves are never blocked by rig: the## IN FLIGHT at the 2026-12-05 wrap-up (resume here)
1. **TE-C false "didn't answer (band 1)"**: fixed and merged into beta (361c4d1). It adds a KT Micro settle step after saving plus one read retry. It has not been tested on the real dongle. A full pytest run on the merged beta stopped at its first failure: 417 passed, 71 skipped, 1 failed. The failure was `test_loading::test_no_stray_windows_flash...`, while two agents were building at the same time. That file passes alone (4/4), so it is flaky under load. Rerun the whole suite without `-x`.
2. **Bluetooth device EQ**: two sonnet agents were building it in worktrees, both started from beta 1e63002:
   - `worktree-agent-a387e1b1cb1b4628b`: shared drivers `squigmatch/hwpeq/bluetooth.py` plus gaia1/gaia3 families, Windows transports (bleak BLE and WinRT SPP), Windows Device EQ UI, and tests `tests/test_hwpeq_gaia.py`.
   - `worktree-agent-a11c9151d08007614`: Android `BleGaiaTransport` / `SppGaiaTransport`, `BLUETOOTH_CONNECT`, bonded-device discovery, AudioTrack silence, and bridge `hw_identify_bt`.

   Their shared contract: report_id 0. BLE payload = the GATT value. SPP payload = the full `FF ver flags len` frame. `identify_bluetooth(name, address)` returns DeviceInfo with params bt / address / needs_audio / gaia. All the facts are in section 10 of `docs/plans/fiio-bluetooth-peq.md`.

   - **Android agent: FINISHED.** Branch `worktree-agent-a11c9151d08007614`, commit 6f28c99, not merged.
     - Results: pytest 707 passed / 71 skipped; Gradle unit tests, debug build and release lint pass; 15 new JVM tests.
     - Bridge `hw_identify_bt` was tested against a stub `identify_bluetooth`.
     - Bluetooth devices appear only after the user ticks "Show Bluetooth devices", which asks for BLUETOOTH_CONNECT. They are not auto-read when the tab opens.
     - Risks it flagged:
       - LE pairing prompt on the phone;
       - the Retro Nano going unreachable after about 10 reconnects (it opens per operation, so it may need a cached connection);
       - all-zero silence routing on some phones;
       - untuned timeouts.

   - **Python/Windows agent: FINISHED.** Branch `worktree-agent-a387e1b1cb1b4628b`, commit 7b0e007, not merged. pytest gave 732 passed / 71 skipped, with 31 new tests in `test_hwpeq_gaia.py`.
     - New files: `hwpeq/bluetooth.py` (identify_bluetooth, info_from_key_fields), `gaia1.py`, `gaia3.py`, `bt_windows.py`. Windows connections stay pooled for 20 s; Bluetooth devices are shown in `ui/device_tab.py`.
     - `service.fit_fixed`: a fixed-band gain fit for the BTR17. `compare_eq` gets gain_tol and fc_rel_tol.
     - PyInstaller hidden imports for bleak and winrt; the requirements are pinned.
     - **Merge note:** the Android bridge `_hw_info` calls `identify_bluetooth(product, address)`, while this agent suggests `info_from_key_fields(d)`. Both work if the JSON carries `address`; prefer `info_from_key_fields` after merging.
     - **Unverified:** the BTR17 one-byte reply payloads (get_eq_set, band count, set_eq_set) and the Windows UI look. A full exe build hasn't been run.
     - Merge order: Python 7b0e007 first, then Android 6f28c99. Expect CHANGELOG conflicts; keep both sides.

   On resume:
   - Check each branch (`git log beta..<branch>`). If an agent died partway, finish its work from the brief.
   - Review, merge Python first, then Android, and run all the tests plus `:app:lintVitalAnalyzeRelease`.
   - Then test on hardware: the Retro Nano and BTR17 are paired with this PC, and the Retro Nano LE side is bonded. Use `tools/gaia_probe/` for reference.
3. **GitHub: binaries only** (the user said yes on 2026-12-05). Done so far:
   - Created the PRIVATE repo `3nz0fred/squigmatch-src` and pushed beta, main and tags to it.
   - Locally, `origin` is now the private repo and `public` is the old public repo. **Never push source to `public` again.** Pushes to `public` are blocked: its pushurl is set to an invalid address. beta and main track `origin` (private). Step (d) has to restore it on purpose with `git config --unset remote.public.pushurl`.
   - Actions are DISABLED on the private repo, so its tag pushes can't build releases.

   Still to do, in order:
   a. **Swap PyQt6 (GPL) for PySide6 (LGPL)**, or buy a PyQt commercial licence. A closed-source exe can't ship GPL PyQt. A subworker can do it mechanically: imports, `pyqtSignal`→`Signal`, `pyqtSlot`→`Slot`, enum and exec differences; pyqtgraph supports PySide6. Run the full suite plus a Windows build and smoke test.
   b. Change the release CI in the private repo to publish assets to the PUBLIC repo (`gh release create -R 3nz0fred/squigmatch` with a fine-grained PAT secret that only has contents:write on the public repo). Assets: the exe, installer, apk, cli exe, SHA256SUMS and .sig. **Drop SquigMatch.py** (it's source). Update `packaging/release.py` (`REPO_URL`, the push remote) to match. Updaters keep reading `3nz0fred/squigmatch` releases, so existing installs keep updating.
   c. Re-enable Actions on the private repo and cut a test beta.
   d. Only after (b) and (c) work: replace the public repo's contents with a README and the release pages. That means an orphan commit, force-pushed main, beta deleted, and no source history left. Confirm with the user right before this step (it's destructive).
   e. Change the "MIT licence · GitHub" line in `squigmatch/ui/settings_window.py` and the Android about screen, the LICENSE (new terms for future versions), and the README. Code already published stays MIT.

ing on the user's answers (which models, phone, HCI snoop capture).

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
