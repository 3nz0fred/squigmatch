# Finish the new Windows app

**Status, 2 January 2027.** The [feature audit](windows-qt-parity.md) covers the local migration and device changes and the separate Qt-free console. See the [Qt retirement checks](windows-qt-retirement.md) for the current evidence and remaining decisions. The Windows Compose work through B20 is implemented locally. See the [Windows checkpoint](windows-checkpoint-2026-12-30.md) for checks and gaps. C11 passed on the hosted trial at `d0dd5bf`. The [runtime cleanup fix](windows-qt-retirement.md#runtime-cleanup-and-trial-at-d0dd5bf) is local. C12 now trims the Windows package by default. The [local Windows accessibility check](windows-qt-retirement.md#local-windows-accessibility-check) covers focus and shortcuts on the rebuilt preview.

Based on reading `beta` at 12413e4. Nothing was run, built or changed. Sizes: S is a small single change, M is one normal reviewable change.

**State on 2026-12-24:** done and merged into local `beta`: A1–A5, B1, B3, B5, B6, B7, B8, B9, B10, B11, C1, C2 (16 of 37).
Left then: B2, B4, B12–B20, C3–C12.

## Rules for every task

- One task, one branch, one review. Never push. Stop only programs you started.
- Tests use temporary home folders, never the user's `~/.squigmatch`. No test touches a real device or the real Equalizer APO folder.
- Leave the DX12 renderer alone. Never open the signing key folder.
- Rules and maths stay in Python. Kotlin only shows results and sequences calls.
- New controls use the existing parts (SmButton, SmField, SmSegmented, SmSwitchRow, SmDropdown, SmChip, SmPane, SmRangeField, SmBandPicker, SmLabelled) and are visible, not buried.
- UI tasks add render tests for Dark, Black and Light, each in Flat and Glass, beside the existing `Desktop*RenderTest.kt` files.
- Every new bridge function gets a wrapper in the shared `Engine` class, a test in `tests/test_bridge.py` (or the named file) and a deliberate timeout group in `SidecarBridge.kt`.

"SENSITIVE" marks tasks that touch user data, updates or devices. These need a second review.

Path short names: `desktop/` is `android/desktop/src/desktopMain/kotlin/app/squigmatch/desktop/`; `shared/` is `android/shared/src/commonMain/kotlin/app/squigmatch/shared/`.

## Order

1. A1 to A5, in any order. These protect data and devices.
2. Features: B5, B6, B7; then B3, B8, B9, B4, B1, B2; then the rest of B.
3. C1 to C5 can run beside B, because they touch different files.
4. C9 and C10, then C6, C7, C8, C11. **B6, C7 and C9 must be finished before the first public build.**

---

# Part A: safety first

## A1. Compare survives an engine restart (M, SENSITIVE: user data)

- **Goal:** if the engine restarts, the comparison comes back before any waiting call runs, and "Last comparison" is never lost by accident.
- **Today:** `Main.kt` `bridge.onRestart` calls only `model.onEngineRestart()` and `headphones.onEngineRestart()`. `compareVm` is created inside `MatchApp.kt`. `SharedCompareViewModel.scheduleSave()` deletes the saved set when the count is 0. After a failed `restoreLast()`, the next add overwrites it. In Qt the comparison is in the same process, so this fault cannot happen there.
- **Files:** `desktop/Main.kt`, `desktop/MatchApp.kt`, `shared/compare/SharedCompareViewModel.kt`.
- **Interface:** `SharedCompareViewModel.onEngineRestart()`. It blocks, runs on the engine thread and follows `MatchViewModel.onEngineRestart()` (line 957). No new bridge function: use `cmp_sets_load`, `cmp_set`, `cmp_ref_*`.
- **Steps:**
  1. Create the Compare view model in Main, or register it as a restart listener there.
  2. Keep the last known comparison state in the view model, and replay it on restart.
  3. Delete "Last comparison" only after the user's own clear or remove.
  4. Do not save until a restore has succeeded, or the user has knowingly started a new comparison.
  5. Name any local-file curves that could not be restored; saved sets do not hold them.
  6. Refresh the device list once after a restart.
- **Tests:** restart then a smoothing change; restart discovered by an add; failed restore then an add; user clear; local curves named in the notice.
- **Acceptance:** killing the engine in a test never empties the comparison or the saved set.
- **Android:** shares the save and delete guards. It has no sidecar to restart.
- **Depends on:** nothing.

## A2. Safe saving for the remaining small files (M, SENSITIVE: user data)

- **Goal:** no file is overwritten because it could not be read, and two apps can share a folder.
- **Today:** `eq_history.py` has only a thread lock. `band_colours.save_state` and `apo_outputs.save_assignments` have no lock and use a fixed temporary name. Slot names in `hwpeq/service.py` (1205-1260) are cached for the life of the process. `rigs.save_user_curve` and `set_acknowledged` write directly. Qt has the same faults.
- **Files:** those five modules, and `hwpeq/catalogue.py` (fixed `.part` name).
- **Interface:** public functions keep their names. All changes go through `safe_file.editing(path, what, parse)` or `safe_file.save(path, what, data)`. Existing true/false results stay; a refusal reaches the user as one plain sentence.
- **Steps:** convert one module per commit; read afresh inside the lock; move damaged files aside; keep one backup of a replaced converter if the user agrees.
- **Tests:** for each file, two processes both keep their changes; an unreadable file is left byte for byte; a damaged file is moved aside and kept; file formats are unchanged. Extend `test_eq_history.py`, `test_band_colours.py`, `test_apo_outputs.py`, `test_hwpeq_service.py`, `test_data_files.py`.
- **Acceptance:** none of these modules writes over a file it could not read.
- **Android and Qt:** both gain it.
- **Depends on:** nothing.

## A3. Whole-file saves in Kotlin, and Slate stays Slate (S, SENSITIVE: user data)

- **Today:** `ThemeStore.save()` can delete the old file before the rename. `DesktopServices.saveBytes` writes straight over the target. Slate's id is `default`, which `Main.kt:63` turns into Ocean.
- **Files:** `ThemeStore.kt`, `desktop/DesktopServices.kt`, `desktop/Main.kt`.
- **Steps:** write a temporary file in the same folder, then `Files.move` with REPLACE_EXISTING, as `DesktopSettings.kt` does. Map only a blank or never-set theme to Ocean, and keep an explicitly chosen `default`.
- **Watch out:** the current saved default may itself be `default`. If a fresh install cannot be told apart from a chosen Slate, record that the user has chosen a theme.
- **Tests:** failed write keeps the old file; first start is Ocean; chosen Slate reopens as Slate.
- **Acceptance:** all three tests pass, and no code path deletes before replacing.
- **Android:** gains the theme file fix.
- **Depends on:** nothing.

## A4. Listening recovers (S)

- **Today:** `audio.py` counts a dead stream as playing, and `start()` reopens only when the stream is None. `ab_desk_start` and `ab_desk_set` ignore source `custom_file`. Loading a file has a 15 second limit.
- **Files:** `squigmatch/audio.py`, `squigmatch_mobile/bridge.py` (2381-2431), `SidecarBridge.kt`.
- **Interface:** `ab_desk_state()` reports whether sound is really playing and the loaded file's name. `ab_desk_set` accepts `custom_file` only when a file is loaded, and otherwise says so.
- **Steps:** treat an inactive stream as stopped; close and reopen it on start; accept the source; move `ab_desk_load_file` to the long timeout group.
- **Tests:** fake stream that dies, then start; load a file, choose pink noise, choose the file again; choose the file with none loaded.
- **Acceptance:** after a lost audio device, pressing Play works without restarting the app.
- **Android:** not affected; it has its own player. Qt gains the stream fix.
- **Depends on:** nothing.

## A5. No accidental device access or wrong engine (S, SENSITIVE: devices)

- **Files:** `bridge.py` (1610-1626), `SidecarBridge.kt` (`spawn`, `repoRoot`).
- **Interface:** with `SQUIGMATCH_NO_DEVICE_SCAN` set, `hw_desk_list()` and `hw_desk_presence()` return `[]` before any device module is imported.
- **Steps:** add the check; make a packaged app without its bundled engine show "SquigMatch is incomplete. Please install it again." and never start `py`; keep the source fallback for development runs only.
- **Tests:** extend `test_no_real_devices.py` to assert the modules are never imported; Kotlin test for the packaged case.
- **Acceptance:** a packaged run with the switch set makes no device call.
- **Android:** not affected.
- **Depends on:** nothing.

---

# Part B: missing features

## B1. Preset library import, export and kinds (S, SENSITIVE: user data)

- **Today:** Qt and Android can export and import the library. The desktop screen imports only .txt, ignores a failed open, uses `exportPreset` only for Copy APO, has no control for `setKind`, and shows a fixed progress text.
- **Files:** `SharedPresetsViewModel.kt`, `SharedPresetsScreen.kt`.
- **Interface:** existing `Engine.presetsExportAll`, `presetsImportAll`, `onlineProgress`; no new bridge functions.
- **Steps:** Import accepts .json (library) and .txt (one preset); add Export library; add an Export menu per preset with the formats Android offers; add IEM/headphone chips; show credits; poll real progress; show a message when a file cannot be opened.
- **Tests:** export then import gives the same presets; importing never removes existing ones; a bad file changes nothing; a failed open is shown.
- **Acceptance:** everything Android's library can export or import, desktop can too.
- **Android:** already has this.
- **Depends on:** nothing.

## B2. Start-up defaults and profiles (M)

**Built 30 December 2026, local.** One shared copy (`settings/ui/SettingsSections.kt`) on Windows and Android, and in the Match page's Profiles window. Found on the way: the PC already had that window, but it deleted without asking. "First in the list" is stored as no value, so the Qt import (C10) must turn Qt's empty device name into no value too. Defaults nobody set show what the engine starts with (`EngineStart`, checked by `tests/test_engine_start.py`).

- **Today:** `MatchViewModel` has `setDefaultDevice`, `setDefaultMaxOut` and `setDefaultLayer`, and Android shows them. The desktop dialog does not, and shows any band count outside 5/8/10/15/20 as 10. It also has no profiles.
- **Files:** new shared `StartupDefaultsSection` and `ProfilesSection`, `desktop/SettingsDialog.kt`, Android `ui/SettingsScreen.kt`.
- **Steps:** move Android's `DefaultsCard` and `ProfilesCard` to shared unchanged; use them on both platforms; use SmRangeField 1 to 100 plus SmBandPicker for bands; keep "First in the list" as the no-default choice for the device.
- **Tests:** each default is applied at start; a connected device still wins; 13 bands shows as 13; profiles save the user's own values, not the device's limits.
- **Acceptance:** Windows and Android show the same defaults and profiles.
- **Android:** same look, one shared copy.
- **Depends on:** nothing.

## B3. About and update check (M, SENSITIVE: updates)

- **Today:** Qt has About (`settings_window.py` ~272-340) and updates (~405-545). The new app has neither.
- **Files:** `bridge.py`, a shared `AboutSection`, `SettingsDialog.kt`, the title bar, `AppSettings`.
- **Interfaces:**
  - `about_info() -> {"version", "licence", "repo_url", "notices"}`
  - `update_check(channel, asset) -> {"current", "available": bool, "version", "page_url", "message"}`, using `updates.check_for_update(channel, asset_name, current)`.
- **Steps:** show version, licence, GitHub, supported-device list status with its check button, Stable/Beta, "Check for updates on start", and Check now. A found update shows a quiet notice in the title bar and opens the release page. Refresh the device list at most once a day.
- **Important:** always pass a fixed asset name. In the packaged engine `running_asset_name()` would return the engine's own file name.
- **Tests:** no network in tests; newer, same, older and beta versions; a release without the desktop file is not offered; no check when the switch is off; opened addresses are limited to the project's own GitHub pages.
- **Acceptance:** nothing is downloaded in this task.
- **Android:** can use the shared layout but keeps its own updater.
- **Depends on:** nothing.

## B4. Build a rig converter (M, SENSITIVE: user data, network)

- **Today:** Qt has `DeriveDialog` and `ConverterCard` in `ui/rig_converter.py`. The new app and Android can only load or remove one.
- **Files:** `rigs.py`, `bridge.py`, `shared/match/ConverterFlow.kt`, a new shared converter card, desktop and Android settings, Android `compare/RigConverter.kt`.
- **Interfaces:**
  - `rig_converter_derive(url_711, url_5128) -> {"source", "pairs", "freqs", "db"}` (long call, installs nothing)
  - `rig_converter_derive_progress() -> {"message"}`
  - Install through the existing `rig_converter_import(text, true)` after the acknowledgement.
- **Steps:** add derive and its progress; add a Build state to `ConverterFlow`; build one shared card with Load, Build and Remove; replace Android's copy with it. Confirm that the import keeps the `source` text; if not, carry it through.
- **Address safety:** the typed addresses must follow the same rule as other user-typed databases. `squig.untrusted()` is per thread, so if it is used it must be entered inside each pool worker.
- **Tests:** fake downloads give the same curve as Qt's path; same address twice; no shared IEMs; Cancel installs nothing; a bad result keeps the old converter.
- **Acceptance:** same result as Qt for the same data, and nothing installed without the acknowledgement.
- **Android:** gains it.
- **Depends on:** A2.

## B5. Equalizer APO remove and status, engine side (M, SENSITIVE: system configuration)

- **Today:** Qt removes in `settings_window._remove_apo` (~172-270). `apo_push.py` has no remove.
- **Files:** `apo_push.py`, `bridge.py`, `ui/settings_window.py`.
- **Interfaces:**
  - `apo_push.remove(cfg_dir, guid, expected_file) -> dict`
  - `apo_desk_remove(output_guid, expected_file, config_dir_override) -> {"ok", "message", "backup"}`
  - `apo_desk_status` also returns `assignments`: a list of `{"guid", "label", "file", "connected"}`, including outputs that are remembered but not present.
- **Steps:** reuse `apo_lock`, `current_assignments`, `_replace` and the backup naming; refuse when the assignment is no longer `expected_file`; make Qt call the same function; refuse a reserved profile name with Qt's message instead of silently renaming it.
- **Tests:** temporary folders only. Remove one of two outputs; remove "all outputs"; file held by another program; config changed since it was shown; lines SquigMatch did not write are kept exactly; Qt's tests stay green.
- **Acceptance:** Qt and the bridge produce the same bytes.
- **Android:** not applicable.
- **Depends on:** A2.

## B6. Equalizer APO administrator permission (M, SENSITIVE: system configuration)

- **Today:** Qt uses `elevate.write_files_as_admin` from `workspace.write_protected` (~196-252). The new app only reports that it has no permission.
- **Files:** `apo_push.py`, `bridge.py`, `SidecarBridge.kt`, `shared/apo/ApoPushDialogs.kt`, `CloseGuard.kt`.
- **Interface:** the push and remove results gain `"needs_admin": bool`. A second call with `allow_admin=true`, made after the user presses "Continue as administrator", asks Windows.
- **Steps:** use `elevate` with its `expected` check; handle ElevationCancelled, ElevationFailed and DestinationChanged with their own messages; take push and remove out of the 60 second limit; make closing wait for the 120 second permission window.
- **Watch out:** the 35 second grace and the closing text ("up to 35 seconds") are too short here. The lock wait of 20 seconds must not cut off another waiting app mid-write.
- **Tests:** fake runner only: accepted, refused, timed out, target changed while waiting, window closed while waiting.
- **Acceptance:** a refusal changes nothing and says so.
- **Unknown:** whether the Windows prompt comes to the front when asked from the engine process. The user must check.
- **Depends on:** B5.

## B7. Equalizer APO output picker and manager (M, SENSITIVE: system configuration)

- **Today:** `ApoPushViewModel` never sends `outputGuid`; there is no name field, no list and no folder choice.
- **Files:** `ApoPushViewModel.kt`, `ApoPushDialogs.kt`, `SettingsDialog.kt`, `AppSettings`.
- **Steps:** add an Output drop-down ("All outputs" and each output) and a profile name; refresh the preview on every change; list current assignments in Settings with Remove (asks first); let the user choose the APO folder and pass it as `config_dir_override`.
- **Tests:** the confirmed preview is exactly what is pushed; changing the output cancels the old confirmation; an unplugged output can still be removed; no APO installed; render tests.
- **Acceptance:** matches Qt's push dialog and manager.
- **Release rule:** do not ship without B6.
- **Depends on:** B5.

## B8. Theme editor in shared code (M, SENSITIVE: user data)

- **Today:** Android's `ThemeEditor.kt` is full screen, and `ThemeController.kt` needs an Android Application.
- **Files:** those two moved to `shared/`, `ThemeStore.kt`, thin Android wrappers.
- **Interface:** `ThemeController(store: ThemeStore, settings: SettingsRepository)` with no Android types. The editor takes `showModeFields: Boolean`, false on desktop.
- **Steps:** move first with no visible change on Android; then add Randomise (if agreed) and a legibility check on SmPalette, covering text at 4.5:1 and signals at 3:1 in all six looks.
- **Tests:** existing Android theme tests stay green; old theme files load; 200 seeded random themes pass the legibility check.
- **Acceptance:** Android looks and behaves as before.
- **Depends on:** A3.

## B9. Custom themes on desktop (M, SENSITIVE: user data)

- **Files:** `SettingsDialog.kt`, `MatchApp.kt` (466), `Main.kt`, `Appearance.kt`.
- **Steps:** gallery of presets and own themes with New, Edit, Duplicate and Delete; live preview; Cancel restores the old look; save the custom theme's own id instead of Ocean; if a chosen theme is missing, use Ocean and say so.
- **Tests:** custom theme survives a restart; Cancel restores; deleting the theme in use; title bar stays legible; render tests.
- **Acceptance:** a custom theme never silently turns into Ocean.
- **Android:** already has it.
- **Depends on:** B8.

## B10. EQ editor small gaps (S)

- **Today:** Android has Zero all gains and Clear all bands. The shared editor has `clearAll()` without a button, no undo keys, and `setDeviceLimits` has no caller.
- **Files:** `SharedEqEditorViewModel.kt`, `SharedEqEditorScreen.kt`, `MatchApp.kt`.
- **Steps:** add both buttons (Clear asks first), each one undo step; Ctrl+Z, Ctrl+Y and Ctrl+Shift+Z, except while a text field has focus; pass the chosen device's limits from the engine's `settings.limitBounds` and band cap.
- **Tests:** one undo restores all bands; typing in a field keeps its own undo; limits follow a device change and never alter existing bands silently.
- **Acceptance:** the editor covers Android's band actions.
- **Android:** already has the buttons.
- **Depends on:** nothing.

## B11. Band menu and own colour schemes (M, SENSITIVE: user data)

- **Files:** `bridge.py`, `band_colours.py`, the shared EQ editor.
- **Interfaces:**
  - `band_colours_get() -> {"scheme", "names", "stops"}`
  - `band_colours_save(name, stops_json)`, `band_colours_choose(name)`, `band_colours_delete(name)`; each returns the same shape
  - `band_colours_preview(stops_json, n, light) -> {"colours"}`
- **Steps:** each change loads, edits and saves inside the lock from A2; add a right-click menu with type, on/off, duplicate and delete; add a scheme editor.
- **Tests:** round trip with a file Qt wrote; bad colours refused; deleting the scheme in use falls back; menu actions are undoable.
- **Acceptance:** Qt and the new app show the same schemes.
- **Android:** has its own; moving it to these functions is a later clean-up.
- **Depends on:** A2.

## B12. Editable fit table (M)

- **Today:** Qt edits in `workspace._on_table_edited` (1887-1912). Rule: type PK, LSC or HSC; 10 to 22000 Hz; gain within 30 dB; Q 0.05 to 50; fitted rows only, not preference rows.
- **Files:** a Qt-free home for the rule in the engine, `session.py` (`filters`), `bridge.py`, `ui/workspace.py`, shared Match screen.
- **Interface:** `fit_edit(kind, row, field, value) -> state`, with field one of `type`, `fc`, `gain`, `q`. A refused edit raises Qt's "Edit ignored: ..." text.
- **Steps:** move the rule and make Qt call it; edit `session.filters`; mark preference rows read-only in the state.
- **Watch out:** a new fit replaces the edits, and an edit during a running fit must be refused. Row numbers must refer to the table as shown, so the call must fail safely if the filters changed in between.
- **Tests:** limits, read-only rows, edit during a fit, and curve, preamp and export all follow the edit; Qt tests stay green.
- **Acceptance:** the same edit gives the same curve in Qt and the new app.
- **Android:** gains it through the shared Match screen.
- **Depends on:** nothing.

## B13. Listen panel signals and own file (S)

- **Files:** shared Listen panel, `desktop/SettingsDialog.kt`.
- **Steps:** put the test signal choice in the panel, including "Your audio file..."; show the file name; choosing it with no file opens the picker; show loading and errors.
- **Tests:** switch to another signal and back; Cancel in the picker keeps the old signal; long file names are cut neatly.
- **Acceptance:** no need to open Settings to change the signal.
- **Android:** already has it.
- **Depends on:** A4.

## B14. Chart zoom, pan and hover (M)

- **Files:** `ResponseChart.kt`, using the wheel handling in `EqResponseChart.kt` as the model.
- **Steps:** wheel zooms frequency around the pointer; Ctrl+wheel zooms dB; drag pans when zoomed; double click resets; hovering shows frequency and each curve's level. The readout uses values already sent by the engine.
- **Tests:** zoom limits, reset, readout at both ends, page scroll does not jump, touch behaviour unchanged.
- **Acceptance:** works on Match and Compare.
- **Android:** touch stays as it is; a mouse gains the same.
- **Depends on:** nothing.

## B15. Compare hand-offs and menu (M)

- **Today:** Qt has "Stack to source/target" (`compare_tab.stack_selected`, 1612). The new app sends one curve with `cmp_to_match`.
- **Files:** `bridge.py`, `SharedCompareViewModel.kt`, the Compare screen.
- **Interface:** `cmp_stack_to_match(curve_ids_json, kind, side) -> state`. Python decides whether the curves can be stacked; targets cannot, and at least two of the same kind are needed.
- **Steps:** multi-select with Ctrl and Shift; right-click menu; open several files at once and report each failure; put the converter button next to the rig warning.
- **Unknown:** whether every compare curve, local files included, can be turned into a Match measurement. Settle this first; if some cannot, refuse the whole stack and name them.
- **Tests:** two curves give Qt's stack; mixed kinds; a target selected; one bad file of three.
- **Acceptance:** same average as Qt.
- **Android:** gains stacking and the menu by long press.
- **Depends on:** A1.

## B16. Change a loaded curve's variant (S)

- **Interface:** `cmp_set_variant(curve_id, variant, cap) -> compare state`.
- **Files:** `bridge.py`, the compare set module, Compare screen.
- **Steps:** follow Qt's `compare_tab.switch_variant` (1259); keep colour, order, pin and offset; use SmDropdown on the row.
- **Tests:** failed download keeps the old curve; choosing a variant already loaded; position and colour kept; reference curves still work.
- **Acceptance:** the row changes in place.
- **Android:** gains it.
- **Depends on:** A1.

## B17. Browse row actions (S, SENSITIVE: user data)

**Implemented locally.** The [populated comparison](windows-qt-retirement.md#populated-windows) led to desktop paging through all results and more compact rows. Browse offers labelled Favourite and Mine actions and explicit Source and Target buttons. Saved rows use negative IDs and check the displayed label before a toggle.

- **Interface:** `list_toggle_entry(kind, entry_key, name) -> {"in_list": bool}`; `name` is one of the bridge's existing `LISTS`, `entry_key` as in `cmp_add`.
- **Files:** `bridge.py`, `BrowseScreen.kt`.
- **Steps:** make the star and Mine icons buttons with labels for screen readers; add "Source" and "Target" to each row, using the existing load call.
- **Tests:** toggling a row does not change what is loaded; saved items with negative ids; both lists stay in step with the loaded card.
- **Acceptance:** no separate library window is needed.
- **Android:** gains it where it uses the shared Browse screen.
- **Depends on:** nothing.

## B18. Device tab extras (S, SENSITIVE: devices)

**Implemented locally.** Search filters saved presets before the six-row limit. A hidden choice cannot be written. Edit in editor clears the preview and its automatic write intent. Save reports errors inside the dump dialog.

- **Files:** shared device screen and view model.
- **Steps:** Save next to Copy in the dump dialog; a search field over saved presets; "Edit in editor" on the write preview, which closes the preview and writes nothing.
- **Tests:** simulator only. "Edit in editor" makes no write call; a new preview is needed afterwards; a failed save is shown.
- **Acceptance:** the write safety steps are unchanged.
- **Android:** has its own device screen, so not automatically.
- **Depends on:** A3.

## B19. Sleep, resume and display changes (M, SENSITIVE: devices)

**Implemented locally.** Windows power and display notifications share a 450 ms timer. Resume clears Listen state, expires idle Bluetooth links, asks for presence only and reapplies the graphics cache cap.

- **Today:** `NativeChrome.kt` handles DPI changes and a recreated window, but not power or display messages. `capGpuCache` runs once.
- **Files:** `NativeChrome.kt`, `Main.kt`, `MatchApp.kt`, `bridge.py`.
- **Interface:** `after_resume() -> {"audio_stopped": bool, "devices_skipped": int}`. It stops the preview sound and drops idle device links. It never writes, and never interrupts a device that is busy.
- **Steps:** handle resume and display change messages, joined into one action; call `after_resume()`; refresh presence; apply the GPU cache cap again; do not start sound by itself.
- **Tests:** two resume messages give one refresh; resume during a simulated write leaves it alone; resume while the engine is restarting.
- **Acceptance:** the app stays usable after resume without a restart.
- **Unknown:** how the renderer, sound library and Bluetooth links behave over real sleep. The user must check.
- **Android:** not affected.
- **Depends on:** A1, A4.

## B20. Error log and start-up notices (S)

**Implemented locally.** The data folder holds a 256 KiB error log with timestamps, stages, exception types and application code locations. Messages, request data and worker output are excluded. Settings opens the folder.

- **Files:** `Main.kt`, `SidecarBridge.kt`, About section if B3 is in.
- **Steps:** write unexpected errors to `error.log` in the data folder with a size limit; show start-up problems in the window; add "Open log folder". Leave out tokens, Bluetooth addresses and the user's folder name.
- **Tests:** size limit; scrubbing; an unwritable folder does not stop the app.
- **Acceptance:** a start-up failure always shows something.
- **Android:** not affected.
- **Depends on:** nothing.

---

# Part C: packaging and shipping

## C1. Icon (S)

- **Files:** `build.gradle.kts`, `Main.kt`, icon files made from the existing SquigMatch artwork.
- **Steps:** one .ico with the usual sizes for the launcher and installer; the same icon on the window.
- **Tests:** the icon file holds all sizes; the window has an icon set.
- **Acceptance:** launcher, title bar and taskbar match. The user checks taskbar grouping.

## C2. Clean engine package (M)

- **Today:** `build_compose_desktop.py` builds with whatever Python runs it, so unrelated packages get in. An existing local engine folder is about 4.77 GB.
- **Files:** that script, a new engine-only requirements lock, a new `packaging/check_bundle.py`.
- **Steps:** build in a fresh environment outside the repository; install only the locked engine packages; fix the `winrt.windows.enumeration` name to match `winrt-Windows.Devices.Enumeration`; stop clearly when the Java or Android paths are missing; check the result against a list of allowed packages and a size limit set from the first clean build.
- **Tests:** the check fails on an unlisted package, on PyQt6 and on an oversized folder; an import check of all device modules without contacting devices.
- **Acceptance:** two clean builds have the same package list, and the measured size is recorded.
- **Unknown:** the clean size.

## C3. Packaged self-test (M, SENSITIVE: devices)

**Portable check passed.** [Check-SquigMatch.exe --self-test](engine-beta.md) owns the interface below so it can observe shutdown. The installed copy passed on the [verified trial at `418ee3c`](windows-qt-retirement.md#hosted-trial-at-418ee3c).

- **Interface:** `desk_self_test() -> {"ok", "version", "checks": [{"name", "ok", "message"}]}`, and a `--self-test` launch option that prints it and exits 0 or 1.
- **Files:** `bridge.py`, `Main.kt`, a packaging script.
- **Steps:** set `SQUIGMATCH_NO_DEVICE_SCAN`, a temporary home and no network; check imports, data files, one small fit and a clean shutdown.
- **Tests:** broken bundle fails; the real home is untouched; no process is left behind.
- **Acceptance:** runs on the installed files, not the source tree.
- **Depends on:** A5, C2.

## C4. Measure start-up (S)

**Portable baseline recorded.** [Ten launches per app](engine-beta.md) with fresh and reused profiles. Tracing uses opt-in markers at the worker handshake, in Compose and in Qt. A reboot-cold trial remains separate.

- **Files:** `Main.kt`, `sidecar.py`, `tools/`.
- **Steps:** record launch, lock, engine ready, first frame, index ready and first usable moment, only when a switch is on; a script runs it ten times and gives the middle and worst values, cold and warm.
- **Acceptance:** a table of measured numbers for the packaged app. No target is fixed before this.
- **Depends on:** C2.

## C5. Faster start-up (M, SENSITIVE: devices)

The [first-frame and interaction check](windows-first-frame.md) covers icon and font preparation, native memory and the Compare chart fix.

The [Windows JVM follow-up](windows-jvm.md) sets a 32 MiB initial heap and C1 level 1 locally. The ceiling remains 256 MiB.

**Built 29 December 2026** · [Startup and memory measurements](compose-c5.md) show the worker ready before first composition in all ten launches. End-to-end gains are small and uncertain. The packaged downloads still contain C4.

- **Before C5:** Python starts in the first composition (`shown.start()`). The first presence check and quick-load run at once.
- **Files:** `Main.kt`, `MatchApp.kt`.
- **Steps:** start Python right after the window lock is held; delay presence and quick-load until the index is ready, has failed, or 5 seconds have passed.
- **Tests:** a second launch never starts Python; restart hooks are registered before the first call; saved defaults still apply before the connected device; index failure does not block devices.
- **Acceptance:** faster than the C4 numbers, measured the same way.
- **Depends on:** A1, C4.

## C6. Preview installer (M, SENSITIVE: updates)

**Built 30 December 2026, not in a release yet.** `packaging/installer-preview.iss`, built and tested by `packaging/build_preview_installer.py` (needs Inno Setup 6).

- "SquigMatch Preview" has its own AppId, folder (`%LOCALAPPDATA%\Programs\SquigMatch Preview`) and shortcut. A folder that holds the current app is refused.
- Setup and uninstall never close the app. They ask for it to be closed; a silent run waits 60 seconds (`/WAITSECONDS`) and then gives up without a change. The engine counts as open too, as it may outlive the window during a device write.
- An upgrade first removes its own `app` and `runtime` folders. The data folder is never touched.
- `--test` installs into a temporary folder, runs the C3 self-test on the installed files, and tries an upgrade and an uninstall with the app open and closed. It compares the current SquigMatch and both data folders before and after.
- The installer is not signed, so Windows may warn about an unknown publisher. See the [verified trial at `418ee3c`](windows-qt-retirement.md#hosted-trial-at-418ee3c) for the CI result.

- **Files:** a new Inno Setup script beside `installer.iss`, `build.gradle.kts`.
- **Steps:** its own AppId, name, folder and shortcuts; remove old program files before copying new ones, but only inside its own folder; wait for the app and engine to close, and never force them; show the full beta version; run C3 on the installed copy.
- **Watch out:** the Qt installer uses `CloseApplications=yes`. Do not copy that here, because it could interrupt a device write.
- **Tests:** install, upgrade and uninstall leave Qt and the data folder untouched; upgrade while the app is open waits. The [local repair rehearsal](windows-qt-retirement.md#local-recovery-and-migration-checks-on-1-january-2027) also checked missing program files.
- **Acceptance:** Qt still starts and updates itself afterwards.
- **Depends on:** C1, C2, C3.

## C7. Verified update install (M, SENSITIVE: updates)

**Built 30 December 2026, not in a release yet.** `squigmatch/app_update.py`, `update_*` in `bridge.py`, the About section and `Main.kt`.

- Only an installed copy (`unins000.exe` beside `SquigMatch.exe`) offers "Download" and then "Restart and update". Any other copy opens the release page.
- The installer goes into `updates` in the data folder. It must be in the signed list with the right hash, and must itself say it is the version that was offered, so that an old signed installer cannot pass as a new one. Whatever fails is deleted.
- "Restart and update" closes the app through its normal closing step. At the end the engine waits for a write, takes the hash again with the file held against changes, and starts the installer. If anything is refused, the app stays open and Settings says why.
- The installer waits for the app to close, replaces it in the same folder and opens it again. The downloaded file is deleted at the next check for updates, normally at the next start.
- Its name is `SquigMatch-Desktop-Setup.exe`, the name the app looks for in a release. C8 must publish it under that name.
- Tried with two installed test builds, a local server and a test key: found, downloaded, a changed file refused, then updated and opened again with the same settings. Not tried with a real GitHub release or during a real device write.

- **Files:** `updates.py`, `bridge.py`, About section, `CloseGuard.kt`.
- **Interfaces:**
  - `update_download(channel, asset, version) -> {"ready": bool, "version"}`
  - `update_progress() -> {"done", "total", "message"}`
  - `update_cancel()`
  - `update_install() -> {"started": bool}`
- **Steps:** reuse `download_verified`, with its signed SHA256SUMS; keep the file in a private folder; check its hash again just before launch; install only when no device or Equalizer APO write is running; then close normally. Do not use `start_replacement`, which swaps one file only.
- **Tests:** wrong signature, wrong hash, missing signature, file changed after download, cancel, older version offered, write in progress. Local test keys only.
- **Acceptance:** an unverified file is never started.
- **Depends on:** B3, C6.

## C8. CI build and publish (M, SENSITIVE: updates)

**GitHub desktop job verified again on 1 January 2027.** The `desktop` job in `release.yml`, checked by `tests/test_release_workflow.py`.

- It builds the engine and the app, then runs the installer's whole test (self-test, upgrade, uninstall) before handing the installer over. It has no secret and may only read the repository.
- A release now has a sixth file, `SquigMatch-Desktop-Setup.exe`, in the signed list. The other five keep their names and jobs. Publishing waits for all three build jobs, so a failed preview build also holds back the current app's release.
- Every branch that has this workflow publishes the preview with its releases. It is only on this branch now: merging it into `beta` or `main` is the decision to publish.
- The packaged self-test now compares the EQ curve (within 0.3 dB) instead of the exact filters. On other kinds of processor the engine picks other filters with the same result, up to 0.12 dB away, and the old check called that a failure. The packages in `windows-preview` still have the old check.
- Rehearsed on this PC from a fresh clone with the job's own commands: all pass in under five minutes. The hosted Windows runner also opened the preview and passed both installed self-tests.

- **Before C8:** `release.yml` published a fixed list of five files.
- **Files:** `release.yml`, release tests.
- **Steps:** add a desktop job with C2 and C3; add its installer to the signed list under one fixed name; keep `SquigMatch.exe` coming only from the Qt build, because old Qt versions update from that name; make publish wait for all jobs.
- **Tests:** extend `test_release.py`: exact file list, no name clash, every file in the signed list. Try it without publishing first.
- **Acceptance:** Qt and Android files are named as before.
- **Depends on:** C6.

## C9. Final data folder (M, SENSITIVE: user data)

**Built 29 December 2026, not in a release yet.** The app has its own folder. See [the findings and version rules](c9-data-folder.md).

- **Installed preview** uses the Java property first, then `SQUIGMATCH_HOME`, then its own folder under Windows app data. Keep Qt in its separate home.
- **Files:** `Main.kt`, `SingleInstance.kt`, `safe_file` users.
- **Steps:** order: `-Dsquigmatch.home`, then `SQUIGMATCH_HOME`, then the folder the user agrees to. Development runs always use a temporary folder. Keep Compose-only files under names Qt does not use. Offer to copy trial data; never move or delete it.
- The [format and concurrency review](c9-data-folder.md) found that older writers can lose changes when sharing a folder.
- **Tests:** the order; both apps open on one temporary folder and both keep their changes; a 9.1.2 folder opens and is still readable by 9.1.2.
- **Acceptance:** no existing file is lost or changed by opening the new app.
- **Depends on:** A2, A3.

## C10. Import Qt settings once (M, SENSITIVE: user data)

**Built 30 December 2026, local.** `QtImport.kt`, called in `Main.kt` before the settings and themes are used. Different from the plan below:

- **In Kotlin, not over the bridge.** The engine needs over a second to start, so the first window would open without the user's theme and defaults. It only reads one JSON file; no fitting rules are involved.
- **Installed app only.** A run with its own home folder (tests, `Start both.exe`) or from the source never looks at `~/.squigmatch`.
- **Never set here** means the key was never saved, or the default has no value. A profile with a damaged part is left out whole; other bad values are left out one by one and the rest comes over.
- **Done** is recorded only after the settings were read back from the disk. A failed save is tried again and adds nothing twice. A Qt file that can't be parsed is said once and not tried again.
- **Lists, presets, recent EQs, saved comparisons and `compare_last`** are copied by the engine (`squigmatch/qt_import.py`, started with `--import-from`) before it opens those files, with each store's own reading and duplicate rules. The Qt files are read without their locks and never moved aside.
  - Each kind is marked in `qt-import.json` once it is saved, so something deleted later doesn't come back. A busy file or a failed save is tried again at the next start.
  - What the new app has stays. A comparison whose name is taken by a different one gets "(earlier app)" behind its name. `compare_last` becomes the new app's "Last comparison" set, which it opens at the start.
  - Band colours and device slot names go the same way; what was chosen or named in the new app stays. The EQ left in the Qt editor is copied by `QtImport.kt`, unless the new editor holds one.
  - Not copied: Equalizer APO outputs, device backups and what the slots of a device last held (the next read brings that back).
- `tests/data/qt_ui.json` is the sample; a Python test checks that the real Qt window still saves that shape.

- **Files:** new Qt-free `squigmatch/settings_import.py`, `bridge.py`, `Main.kt`.
- **Interface:** `desk_import_settings() -> {"found": bool, "defaults", "profiles", "theme", "update_channel", "compare_last", "skipped": []}`. It only reads.
- **Steps:** read Qt's files directly, because `ui_settings.py` imports PyQt6; keep values the user already set in the new app; record that the import ran only after it was saved; say in one line what was brought over.
- **Tests:** Qt files unchanged byte for byte; missing, damaged and unknown values are skipped; it runs once; a failed save tries again next time.
- **Acceptance:** a Qt user sees their own defaults on first start.
- **Depends on:** B2, B9, C9.

## C11. Notices and documents (S)

**Locally verified on 30 December 2026.** See [the C11 checks](windows-checkpoint-2026-12-30.md#c11-local-verification-30-december-2026).
The build checks the actual frozen imports, JARs, native files and Java modules. The installer test
compares the delivered files on install and upgrade. The [verified trial at `418ee3c`](windows-qt-retirement.md#hosted-trial-at-418ee3c) passed local installation, migration and removal. All 396 files matched clean installs in both directions between the two January trials.

- **Files:** `THIRD_PARTY_NOTICES.md`, README, privacy page, guides, `CHANGELOG`, roadmap.
- **Downloads:** the standard installer and portable executable still use Qt. The Compose installer has its own name and can be offered alongside them.
- **Steps:** add the bundled Java runtime, Skiko and JNA, and anything C2's package list shows; describe the data folder, update checks and preview status; no personal paths or names.
- **Tests:** a check that every package in the bundle has a notice.
- **Acceptance:** every statement matches the released build.
- **Depends on:** C2, C7, C8, C9.

## C12. Trim the Windows icon library (M)

The [local C12 experiment](windows-checkpoint-2026-12-30.md#c12-icon-comparison) reduced the
combined icon libraries by 99.33% and the installer by 27.16%. All 71 icons rendered identically.
Windows packaging now selects icons automatically. Android and development dependencies stay unchanged.
See the [paired startup and memory measurements](windows-checkpoint-2026-12-30.md#c12-performance).

---

# Checks only the user can do

1. A real Equalizer APO push, remove and administrator prompt, and whether the prompt comes to the front.
2. Sleep and resume with sound playing and a device connected.
3. Moving the window between monitors with different scaling.
4. Taskbar icon and grouping.
5. One real update from one beta to the next.
6. Review an upgrade with a representative personal library. The [synthetic library](windows-qt-retirement.md#local-recovery-and-migration-checks-on-1-january-2027) passed migration, restore and undo.

# Remaining environment checks

- Reboot-cold startup time on a clean machine.
- Whether the Equalizer APO folder is normally writable without permission.
- Real behaviour of graphics, sound and Bluetooth over sleep or a display change.

# Questions reviewed locally

- [C9](c9-data-folder.md) found lost saves with concurrent old writers. Keep the two folders separate.
- B15 accepts compatible measurements, including local files. Targets, mixed kinds and incompatible rigs are refused. Saved local files need to be reopened.
- Two indexed curves retained their IDs after save and reload. The stack and spread matched Qt on both sides. Continue to handle missing curves on engine restart.
- The band history and all seven ranges now have [numerical comparisons](windows-qt-retirement.md) against the Qt workspace. Visual review is separate.
