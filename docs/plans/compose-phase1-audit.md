# Android code audit for the Compose Multiplatform move (2026-12-19)

This is a read-only audit of `android/app/src/main/java/app/squigmatch/android/`: 89 files, 22,270 lines. A Haiku worker did the audit, and the lead
checked it against the spec.

## Totals
| Category | Files | Lines | Meaning |
|---|---|---|---|
| SHARE | 33 | 5,556 | Pure Kotlin or Compose, which can move unchanged. Six of these need the multiplatform Material icons. |
| SPLIT | 43 | 13,684 | 22 use Android APIs. 21 use only JVM APIs: String.format/Locale, java.util.concurrent, java.io.File, BigDecimal, @Volatile, @JvmOverloads. That is fine in a source set shared only by Android and JVM. |
| ANDROID | 13 | 3,030 | Platform only: USB/BLE/SPP transports, audio, Chaquopy, Activity, updater, file picker. |

## Key facts
- **Engine choke point:** `Engine.kt`.
  - The class is `class Engine private constructor(private val bridge: PyObject)`. It has about 90 typed methods, all going through
    `private fun call(name, vararg args): String`, which is `bridge.callAttr` with PyException mapped to EngineError.
  - The Chaquopy entry point is `Engine.get(context)`.
  - `hwRead`, `hwWrite`, `hwProbe` and `hwDac` pass a live Android transport object into Python. So desktop Device EQ must use Python-side transports through the sidecar.
- **Icons:** 22 files import material icons. There are 52 distinct icons, all Rounded. Use JetBrains' multiplatform material-icons-extended artifact, or vectors.
- **Resources:** there are no R.*, stringResource or painterResource uses in Kotlin. Only two theme files read assets: `ui/theme/Glass.kt:87` (styles.json) and `ui/theme/ThemeStore.kt:117` (themes.json).
- **Tests:** 35 files, 4,854 lines, all JUnit 5 with no Robolectric.
  - Shareable: AbDsp, Biquad, CompareChartData, CompareRefs, EqSession, KnobGesture, PeakSearch, PresetLogic, FlowLogic, GlassControls, StyleSpec, MatchPageLogic, DefaultSchemeExport and Version.
  - 8 tests only need `Engine.json`, so moving that into a shared file frees them.
- **View models:** most extend `AndroidViewModel(Application)`. Phase 2 and later move them to plain `ViewModel`, with injected platform services: settings store, clipboard, file picker, share and audio.

## Per file
| path | lines | category | blockers |
|---|---|---|---|
| ChartMapping.kt | 35 | SHARE | none |
| Engine.kt | 261 | ANDROID | Chaquopy; Context in get(); companion json can move |
| MainActivity.kt | 64 | ANDROID | Activity, Intent, UsbManager, enableEdgeToEdge |
| MainViewModel.kt | 669 | SPLIT | AndroidViewModel; Configuration; ActivityNotFoundException; Updater; String.format |
| Model.kt | 418 | SHARE | none |
| audio/AbCard.kt | 168 | SPLIT | OpenDocument launcher; LocalContext; icons; format |
| audio/AbDsp.kt | 321 | SHARE | none |
| audio/AbMixer.kt | 194 | SPLIT | @Volatile |
| audio/AbPlayer.kt | 263 | ANDROID | AudioTrack/AudioManager/focus, receivers, Build.VERSION |
| audio/AudioFileDecoder.kt | 104 | ANDROID | MediaCodec/MediaExtractor, Uri, Context |
| chart/BandHistoryChart.kt | 122 | SPLIT | format |
| chart/ChartColorStore.kt | 38 | SPLIT | SharedPreferences; format |
| chart/ChartColors.kt | 85 | SHARE | none |
| chart/ChartData.kt | 360 | SHARE | none |
| chart/ChartLegend.kt | 86 | SHARE | none |
| chart/CompareChart.kt | 141 | SHARE | none |
| chart/CompareChartData.kt | 74 | SHARE | none |
| chart/FreqWindow.kt | 50 | SHARE | none |
| chart/ResponseChart.kt | 585 | SPLIT | String.format(Locale.US) |
| compare/CompareDtos.kt | 170 | SHARE | none |
| compare/CompareLogic.kt | 266 | SPLIT | String.format x14 |
| compare/CompareRefs.kt | 152 | SHARE | icons |
| compare/CompareScreen.kt | 560 | SPLIT | clipboard; share Intent; CreateDocument; LocalContext; icons |
| compare/CompareSheets.kt | 394 | SPLIT | OpenDocument; clipboard; icons |
| compare/CompareViewModel.kt | 378 | SPLIT | AndroidViewModel |
| compare/RigConverter.kt | 166 | SPLIT | OpenDocument; Engine.get(context) |
| device/BleGaiaTransport.kt | 341 | ANDROID | BluetoothGatt etc. |
| device/BluetoothLogic.kt | 357 | SPLIT | java.util.concurrent, IOException |
| device/BtPresence.kt | 104 | ANDROID | Bluetooth profiles, permissions |
| device/DeviceCharts.kt | 159 | SPLIT | format |
| device/DeviceDtos.kt | 78 | SHARE | none |
| device/DeviceLogic.kt | 224 | SPLIT | String.format |
| device/DeviceScreen.kt | 1120 | SPLIT | clipboard; share; permission launcher; BackHandler; icons; SimpleDateFormat |
| device/DeviceTransport.kt | 262 | ANDROID | USB/BT receivers |
| device/DeviceViewModel.kt | 896 | ANDROID | AndroidViewModel; prefs; USB/BT managers; UsbDevice in AttachedDevice |
| device/FitPreviewSheet.kt | 141 | SPLIT | String.format |
| device/HidFraming.kt | 191 | SPLIT | @JvmOverloads |
| device/ReportQueue.kt | 36 | SPLIT | LinkedBlockingDeque |
| device/SilencePlayer.kt | 153 | ANDROID | AudioTrack, PowerManager |
| device/SppGaiaTransport.kt | 183 | ANDROID | BluetoothSocket |
| device/UsbHidTransport.kt | 236 | ANDROID | android.hardware.usb |
| eq/BandColourUi.kt | 225 | SHARE | icons |
| eq/BandColours.kt | 370 | SPLIT | format; synchronized |
| eq/Biquad.kt | 109 | SHARE | none |
| eq/EqBandViews.kt | 794 | SPLIT | format; icons |
| eq/EqEditorScreen.kt | 692 | SPLIT | clipboard; Intent; BackHandler; OpenDocument; prefs; icons |
| eq/EqEditorViewModel.kt | 373 | SPLIT | AndroidViewModel; File |
| eq/EqGraph.kt | 518 | SHARE | icons |
| eq/EqModel.kt | 245 | SHARE | none |
| eq/EqPersist.kt | 94 | SPLIT | File; BigDecimal |
| eq/EqSession.kt | 184 | SHARE | none |
| eq/KnobGesture.kt | 24 | SHARE | none |
| presets/PresetDetailSheet.kt | 343 | SPLIT | format; icons |
| presets/PresetDialogs.kt | 137 | SHARE | none |
| presets/PresetLibraryScreen.kt | 504 | SPLIT | clipboard; Intent; Uri; launchers; BackHandler; icons |
| presets/PresetLogic.kt | 106 | SHARE | none |
| presets/PresetsViewModel.kt | 313 | SPLIT | AndroidViewModel |
| ui/App.kt | 308 | SPLIT | Activity; UsbManager intent; BackHandler; icons |
| ui/AppSettings.kt | 166 | SPLIT | SharedPreferences wrapper |
| ui/BrowseLogic.kt | 94 | SPLIT | format |
| ui/BrowseScreen.kt | 201 | SPLIT | depends on MainViewModel; icons |
| ui/ColourSheet.kt | 137 | SHARE | none |
| ui/Components.kt | 163 | SHARE | none |
| ui/ConnectedFit.kt | 45 | SHARE | none (its test needs AttachedDevice moved) |
| ui/ExportSheet.kt | 187 | SPLIT | clipboard; Intent; CreateDocument; icons |
| ui/FitCard.kt | 319 | SHARE | icons |
| ui/FitLogic.kt | 200 | SPLIT | Locale/format |
| ui/FlowLogic.kt | 195 | SHARE | none |
| ui/FullscreenChart.kt | 116 | SPLIT | format; icons |
| ui/MatchScreen.kt | 426 | SPLIT | format; icons |
| ui/PickedFile.kt | 17 | ANDROID | ContentResolver/Uri |
| ui/ResultCard.kt | 281 | SPLIT | LocalContext for ChartColorStore; icons |
| ui/SettingsScreen.kt | 776 | SPLIT | Build.VERSION; Intent/Uri |
| ui/SideCard.kt | 337 | SPLIT | OpenDocument; readPickedFile; icons |
| ui/StyledSlider.kt | 108 | SHARE | needs Glass.kt LocalStyle shared |
| ui/StyledSwitch.kt | 77 | SHARE | same |
| ui/TargetCurvePicker.kt | 145 | SHARE | icons |
| ui/Theme.kt | 130 | SPLIT | Build.VERSION + LocalContext (dynamic colour) |
| ui/theme/Glass.kt | 694 | SPLIT | Application; assets styles.json; Log |
| ui/theme/GlassControls.kt | 230 | SHARE | none |
| ui/theme/GlassMath.kt | 94 | SPLIT | BigDecimal |
| ui/theme/StyleSpec.kt | 148 | SHARE | none |
| ui/theme/ThemeEditor.kt | 331 | SHARE | icons |
| ui/theme/ThemeSpec.kt | 96 | SHARE | none |
| ui/theme/ThemeStore.kt | 137 | SPLIT | Application; assets themes.json; File |
| ui/theme/TonalPalette.kt | 194 | SPLIT | format |
| update/Releases.kt | 92 | SPLIT | format |
| update/Updater.kt | 146 | ANDROID | install intents, FileProvider, HttpURLConnection |
| update/Version.kt | 44 | SHARE | none |
