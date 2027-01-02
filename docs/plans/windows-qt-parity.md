# Windows Qt dependency and feature audit

## Decision on 2 January 2027

Keep the current Qt fallback while qualifying the Compose installer. The Windows desktop app
and its Python worker have no runtime requirement for Qt. The existing release still serves
people who launch Qt directly, including through the console. Changing those downloads is a
separate compatibility decision. See [release and rollback checks](windows-qt-retirement.md#remaining-checks).

## What still uses Qt

The source inventory counted Python files with explicit PyQt, PySide, pyqtgraph or legacy
UI imports, including the relative UI entry point. It counts files once, even with several
imports. It cannot detect every dynamic import. The packaged worker audit and the standalone
console archive check cover that separate risk.

| Area | Finding | Keep or change |
|---|---|---|
| Python runtime | 25 files under `squigmatch/ui` and one conditional dispatch in `squigmatch/__main__.py` | Keep for no arguments, `gui` and `--self-test`. Only UI initialisation selects the pyqtgraph binding. |
| Shared engine | No direct UI imports in engine logic or the mobile bridge | Keep the worker exclusions in `build_compose_desktop.py` and `check_bundle.py`. The Android source set also excludes the UI. `qt_import.py` reads JSON and needs no binding. |
| Packaging and review | Six files. `build.py`, `make_desktop_icon.py`, `entry_gui.py`, `entry_cli.py`, `check_preview_views.py`, `check_preview_migration.py` | Keep the Qt artwork generators and reference comparisons until replacements and migration fixtures are accepted. A checked-in icon serves the console build. |
| Dependencies and tests | 29 test files in the import scan. Legacy requirements, locks and Qt test tooling remain. | Use `requirements-engine.txt` for the worker. Retain offscreen GUI tests until the fallback and old updater are out of support. Preserve engine, CLI and migration tests afterwards. |
| Delivery | The release workflow still packages the legacy portable, setup, console and script alongside Compose. | Preserve every updater filename. Keep notices and artwork licensing with the assets in use. Never send a different installer under a legacy name. |

### Reproduce the console check

Use the Windows engine build environment with PyInstaller. The `devices` command lists
fitting profiles from files. No device discovery is needed.

```powershell
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:QT_QPA_PLATFORM = "offscreen"
python packaging/build.py --headless-cli --dist dist/Qt-Audit
python packaging/build.py --script --dist dist/Qt-Audit
python packaging/smoke_test.py --headless-cli dist/Qt-Audit
```

The separate executable displays help with no arguments and has no GUI command. The script
still embeds the GUI for users who install its dependencies. The console paths matched the
same local measurements exactly. The executable archive check covered libraries and Python modules.

## Workflow comparison

Reviewed the Qt main window, workspace, editor, compare, library, settings, fit, rig conversion
and device screens against the desktop entry points, shared models and bridge. The table records
implementation and test coverage. Real-world acceptance is still open where indicated.

| Workflow | Compose coverage and evidence | Boundary or difference |
|---|---|---|
| Browse and Match | Source and target selection, paging, local curves, fitting limits, shelves, smoothing, preferences and result hand-offs. `DesktopMatchWiringTest`, `DesktopMatchRenderTest`. | The populated 800-item fixture checks the last page. Live provider availability is independent. |
| Editor and charts | Manual filters, preamp, flat layouts, undo, redo, restore, graph and band colours. `DesktopEditorExtrasRenderTest`, `EditorKeysTest`, `QtImportTest`. | The editor holds 12 bands. Keep full-fit export and device paths separate from editor truncation. Check live dragging across display scales. |
| Compare and library | Named and last-open comparisons, favourites, lists, recent EQs and presets. `DesktopCompareRenderTest`, `CompareRestoreRenderTest`, `DesktopPresetsRenderTest` and the installed migration check. | Independent stores after import. A rollback to Qt does not sync later edits. |
| Settings and fitting | Defaults, named profiles, themes, update choices, custom fitting limits, data folder and backup recovery. `QtImportTest`, `test_qt_import.py`, `DataFolderTest`, `StartupSettingsTest`. | A custom rig correction changes measurements. Import or derive it explicitly and acknowledge the effect. |
| Export, Listen and Equalizer APO | Export, A/B controls, output selection and administration paths. Bridge tests, `DesktopApoPickerRenderTest`, `DesktopApoAdminRenderTest`. | Simulated playback and system changes only. Check prompts, assignment and removal on an authorised test system. |
| Device EQ | Visibility filter, read, fit preview, optional name, backup, write, verification, restore and DAC controls. `DesktopDeviceRenderTest`, `DeviceSafetyViewModelTest`, `SafetyDialogsRenderTest` and fake transports. | No hardware qualification. Existing backup files and output assignments stay separate. Never replay an automatic naming preference. |
| Lifecycle and support | Startup, diagnostics, updates, close and resume. `DesktopAboutRenderTest`, `ResumeTest`, `CloseWindowTest` and the installer lifecycle test. | Check real suspend, taskbar pinning, reboot-cold launch, assistive technology and a signed version change separately. |

## Migration and safety decisions

- A first settings import carries across source, target, post, EQ and error colours, flat
  layouts with saved bands, and the USB filter. A saved reset counts as a choice. Completed
  settings imports stay complete so an upgrade cannot replay previously cleared settings.
- Custom fitting limits have their own completion flag, compatible with the previous import
  record. An older preview can receive enabled valid entries if its file is absent or still
  the exact generated example. Edited, empty or damaged destination files stay untouched.
  Disabled source entries are ignored. Malformed entries are reported. Qt files stay read-only.
- Showing all USB entries does not expand automatic selection to non-audio entries. Hiding a
  selected non-audio entry clears its stale state and write preview.
- A slot name starts blank. The user can explicitly take a suggestion or type a valid name.
  Check the selected device and naming rule, then require verified EQ readback and confirmation
  of the active writable slot before naming. Keep the backup and EQ result if naming fails.
  Ordinary Rename remains a local label. No hardware protocol was added.

## Local verification

The local unsigned 9.2.0-beta.5 installer in `dist/Windows-Qt-Audit` is 90,772,742 bytes.
SHA-256 `a113fcd0d555aa0d19aa6e3c72091f578bbcf6b26d164f66aa258a1a91a0f5a6`.
The offline build reused the checked engine environment. The later [hosted trial and cleanup verification](windows-qt-retirement.md#hosted-trial-on-2-january-2027) covers the final revision.

- All four installed payload comparisons matched 401 files and the notices. Process and
  shortcut identity matched. The installer protected an unrelated folder and an open app,
  removed obsolete runtime files, repaired missing files and preserved test data on removal.
- The installed preview passed three synthetic migration launches, including fitting limits,
  graph colours and USB visibility. Both apps opened with separate presets. The engine returned
  800 sorted rows in three pages. A mixed library with 129 presets, 256 list entries, 30 history
  entries and 16 comparison sets passed twice. Recovery rejected an incomplete restore, accepted
  a repaired copy and resumed interrupted undo.

| Local suite | Passed | Skipped |
|---|---:|---:|
| Full Python | 2,196 | 110 |
| Full generated script | 817 | 142 |
| Android debug unit | 396 | 0 |
| Shared desktop | 550 | 1 |
| Windows desktop | 330 | 0 |
| Final focused Python | 118 | 94 |
| Final embedded CLI and bridge | 8 | 94 |

For final full-suite results see the [hosted checkpoint](windows-qt-retirement.md#hosted-trial-on-2-january-2027). The two earlier full Python runs began before the final bridge and fitting-profile changes. The focused
runs used the final sources and a regenerated script. The bridge harness runs its cases in a
fresh interpreter and skips the duplicate cases in the parent. The Kotlin suites used the final
code and included the populated review views. The skipped Kotlin case was a slider timing benchmark.
Do not add the focused counts to the full counts. Run the complete suites together on the final
tree before any future push.
