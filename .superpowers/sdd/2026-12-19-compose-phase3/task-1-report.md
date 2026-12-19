# Task 1 report: platform services

Interfaces (commonMain, `app.squigmatch.shared.platform.PlatformServices.kt`): SettingsStore (+ SettingsFiles opener by file name), FilePicker (suspend openText/openBytes/saveText/saveBytes), Clipboard, Sharer (returns ShareOutcome: Shared / CopiedInstead / Failed), UrlOpener, PlatformServices holder, LocalPlatformServices CompositionLocal.

Desktop (shared desktopMain `DesktopSettings.kt`, `DesktopServices.kt`): one settings.json `{store: {key: value}}` written atomically, bad file moved to .bad; AWT FileDialog run via SwingUtilities.invokeAndWait from Dispatchers.IO (UI thread never blocks), seams FileChooser / clipboard supplier / browse lambda for tests; share = copy; URL opener accepts http/https only. `desktopPlatformServices(settingsFile)` builds the set. Not yet wired into :desktop Main (task 2/3 does it; use File(trialHome(), "settings.json")).

Android (:app `platform/AndroidServices.kt`): AndroidSettingsFiles/Store over SharedPreferences (same file names, keys, native types), ActivityResultBridge (register in Activity.onCreate; continuation per request) behind DocumentLauncher + DocumentIo seams, AndroidFilePicker, AndroidClipboard, AndroidSharer (ACTION_SEND chooser), AndroidUrlOpener, `androidPlatformServices(activity)`. No existing Android screen was changed.

## SharedPreferences inventory (unchanged)
- squigmatch_settings: theme, dynamic_colour, theme_id, style, update_channel, check_updates_on_start, default_tab, default_smooth, default_bands, default_device, default_max_out, default_shelves, default_layer, profiles
- squigmatch_ui: graph_colours
- device_eq: show_all_usb, show_bluetooth
- eq_hints: knob_gesture

## Tests
Desktop 9 (DesktopServicesTest), Android 7 (AndroidServicesTest, fake SharedPreferences). Totals: app 344, shared 85, desktop 26 = 455, 0 failures, assembleDebug OK.
Note: the first Gradle run hit a transient Kotlin incremental-cache "Storage already registered" error; a rerun was clean.
