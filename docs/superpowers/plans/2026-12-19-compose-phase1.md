# Compose transition — Phase 1: scaffolding + desktop trial

**Done** (9.2.0-beta.2). The unticked boxes below are not open work.

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** add the `:shared` (Kotlin Multiplatform) and `:desktop` (Compose for Desktop) modules beside `:app`, move the theme and chart core into
shared code, connect the desktop to the real Python engine through a worker process, and show a first desktop Match window in the
Reference design 2 layout. The Android app must keep building, and its tests must keep passing, after every task.

**Spec:** `docs/superpowers/specs/2026-12-19-compose-transition-design.md`.

**Visual reference:** `.design/overhaul/reference-2/match.html`, git-ignored. Run the `design-mockups` server in `.claude/launch.json` to view it.

**Branch:** `compose-transition`, created from `beta`.

## Global constraints

- **Versions:** Kotlin 2.4.21, Compose Multiplatform 1.12.2, AGP 9.5.1. The shared module uses `com.android.kotlin.multiplatform.library`.
  Do not add `org.jetbrains.kotlin.android` (AGP 9 has Kotlin built in). Keep Chaquopy only in `:app`.
- **Targets:** Android plus `jvm("desktop")` only.
- **JDK APIs in shared code:** first check whether a source set shared only by Android and JVM can use JDK APIs (`String.format`,
  `java.util.concurrent`, `java.io.File`). If it can, use that shared JVM source set for shared code. If it can't, use expect/actual helpers.
  Record the answer in the task report.
- **Android build and tests:** from `android/`, run
  `JAVA_HOME="$LOCALAPPDATA/BeeWare/briefcase/Cache/tools/java17" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk" ./gradlew.bat --no-daemon -q --no-build-cache cleanTestDebugUnitTest testDebugUnitTest assembleDebug`.
  It must pass, with the result XML newer than your last edit.
  - 371 Android unit tests passed before phase 1. The count may only change by tests that were moved or added; none may be lost.
- **Python:** use `py -3.10`. Engine API reference: `android/ENGINE_API.md`. The bridge is `squigmatch_mobile/bridge.py`.
- **Git:**
  - Commit on `compose-transition`, using `git -c user.name=3nz0fred -c user.email=63821651+3nz0fred@users.noreply.github.com commit`.
  - End messages with a blank line, then `Co-Authored-By: Claude <model> <noreply@anthropic.com>`.
  - Stage explicit paths. Never push. Never send anything to a real device.
- **No new UI behaviour on Android in phase 1:** moved code must render the same.
- **Look (task 4):** match Reference design 2. Lifted dark surfaces, sentence-case labels, mono only for numbers, controls that look pressable, and Glass that is optional.
- **The audit of which Android files can move** is in `docs/plans/compose-phase1-audit.md`.

## Review focus

1. **The Android build breaks when files move.** After every task the Android build and unit tests must pass, with the same test count or more.
2. **The sidecar stalls or dies.** A hung Python call must not freeze the desktop UI (call it off the UI thread, with a timeout). A crashed
   process must be restarted. stdout must carry JSON lines only: route Python logging and prints to stderr.
3. **Encoding:** non-ASCII names (e.g. "Thieaudio Monarch MkIV — [Bass Audio]", em dashes) must round-trip through the pipe as UTF-8.
4. **Engine paths and home dir:** the desktop worker must use a test or temp home (`start(home)`), never the user's real
   `~/.squigmatch`, in tests.
5. **Fonts and icons missing on desktop:** the 52 Material icons must render, through the multiplatform icons artifact or vector resources.

---

### Task 1: Gradle scaffolding (`:shared`, `:desktop`)
**Files:**
- `android/settings.gradle.kts` and `android/build.gradle.kts`.
- `android/gradle/libs.versions.toml` (add `kotlin-multiplatform`, `android-kotlin-multiplatform-library`, `compose-multiplatform` 1.12.2 and the compose plugin).
- New: `android/shared/build.gradle.kts` and `android/desktop/build.gradle.kts`, with a minimal `commonMain` file and a `desktop` main that opens an empty window titled "SquigMatch".
- `android/app/build.gradle.kts` depends on `project(":shared")`.

Steps:
- [ ] Add the modules.
- [ ] Run the Android check above, which must pass with 371 tests.
- [ ] Run `./gradlew.bat :desktop:compileKotlinDesktop :shared:compileKotlinDesktop` and confirm it succeeds.
- [ ] Do the JDK-API check from the global constraints and report the answer.
- [ ] Commit.

### Task 2: Move the theme and chart core into `:shared`
**Move** (keep the package names `app.squigmatch.android.*` so imports don't churn):
- From `ui/theme/`: ThemeSpec, StyleSpec, GlassControls, GlassMath, TonalPalette.
- From `chart/`: ChartColors, ChartData, ChartMapping, FreqWindow, ChartLegend, ResponseChart.
- Model.kt.
- Engine's companion `json` (a new shared `EngineJson.kt`).
- From `update/`: Version.kt.

**Asset loading:** `Glass.kt` loads `styles.json` and `ThemeStore.kt` loads `themes.json` from Android assets. Add an expect/actual
`readBundledText(name): String`. On Android it reads assets. On desktop it reads the classpath resources that the `:desktop` build copies from
`squigmatch/data/` (one copy in the repo, copied at build time like `:app` does). Move the parts of Glass.kt and ThemeStore.kt that don't need
`Application`, and keep the Application-bound controller in `:app`.

**Tests:** move the unit tests of the moved code with it (GlassControls, StyleSpec, DefaultSchemeExport, Version, EngineJson users) to `:shared` tests, so they run on
the JVM. The total count across `:app` and `:shared` must stay at 371 or more.

Steps:
- [ ] Move the code.
- [ ] Android check: same rendering, same test total.
- [ ] Run `:shared:desktopTest` and confirm it passes.
- [ ] Commit.

### Task 3: Engine boundary and Python sidecar
- **`commonMain`:** an `EngineBridge` interface with `suspend fun call(fn: String, args: List<JsonElement>): String`.
  The typed `Engine` API (search, load, set_settings, fit, state, fit_progress, target_curves… as used today) moves onto it as a shared
  `Engine` class that takes an `EngineBridge`. `androidMain` / `:app` has `ChaquopyBridge`, which wraps the existing `bridge.callAttr` path.
  Device calls that pass a live transport object (hwRead/hwWrite/hwProbe/hwDac) stay Android-only, in `:app`.
- **Python:** `squigmatch_mobile/sidecar.py`.
  - The entry point is `py -3.10 -m squigmatch_mobile.sidecar --home <dir>`.
  - It reads one JSON object per line from stdin, `{"id": n, "fn": "search", "args": [...]}`, and writes one line to stdout,
    `{"id": n, "ok": true, "result": <bridge's JSON text, parsed>}` or `{"id": n, "ok": false, "error": "..."}`.
  - stdout and stdin use UTF-8. Logging and prints go to stderr.
  - Only names in `bridge` that don't start with `_` may be called.
- **`desktopMain`:** `SidecarBridge`. It spawns the process (the Python executable is configurable; dev default `py -3.10`; the working dir is the repo
  root so `squigmatch` imports), sends one request at a time, matches responses by id, applies a per-call timeout (default 120 s), and restarts and
  replays `start` if the process dies.
- **Tests:**
  - Python, `tests/test_sidecar.py`: start, search and an unknown function, with a non-ASCII round trip, using a temp home.
  - Kotlin `:shared:desktopTest`: start the real sidecar and call `start` and `search("iem", "Blessing 2")`. If Python isn't available, the test is skipped with a message.
- [ ] Implement, test and commit.

### Task 4: Desktop trial: Match window in the Reference design 2 layout
- **The window:** `:desktop`'s main opens a 1440×900 window. Use a Windows 11 Mica backdrop if the ComposeWindowStyler library (or an equivalent) works with
  CMP 1.12.2. If it doesn't, use a solid window colour and note it.
- **The top band:** Source and Target, each with a search field and a results list for picking, and Swap. The result: error before → after, filter count and preamp. A big Fit EQ button.
- **Centre:** the shared ResponseChart with target, source and source + EQ.
- **Right column:** Fit settings. The bands chips, Max out and the limits, each wired to set_settings.
- **Bottom bar:** placeholder buttons (APO, Send, Export), disabled with the tooltip "Phase 7".
- **Engine:** everything runs through SidecarBridge. Run the fit off the UI thread, show its progress, and keep the window responsive.
- **Theme:** use the shared theme (Dark, Ocean) and Reference design 2 styling where practical. Full component parity is phase 2.
- **Report these measurements:**
  - cold start to first frame;
  - time for the index to load;
  - time to fit;
  - resident memory of the JVM and of the Python process;
  - the size of `:desktop:createDistributable`, not counting Python.
- [ ] Implement.
- [ ] Take a screenshot (`.design/overhaul/phase1/desktop-trial.png`, git-ignored) and look at it.
- [ ] Commit.
