package app.squigmatch.android.ui

import app.squigmatch.android.Settings

// Pure Kotlin (no Android imports) so the app's navigation and hand-off rules can be unit-tested on the JVM.

/** Where the app can be. The first five are the bottom bar's tabs; Settings is a full screen opened from a gear. */
enum class Route(val isTab: Boolean, val label: String) {
    Match(true, "Match"),
    Compare(true, "Compare"),
    Editor(true, "Editor"),
    Presets(true, "Presets"),
    Device(true, "Device"),
    Settings(false, "Settings"),
}

/**
 * The back stack: a small list of routes, the last one on screen. It is never empty and always starts at Match.
 * Picking a tab in the bar starts over from Match (a tab is a place, not a step); a hand-off ("Open in editor",
 * "Send to DAC") pushes, so Back returns to where it came from.
 */
data class NavStack(val entries: List<Route> = listOf(Route.Match)) {
    val current: Route get() = entries.lastOrNull() ?: Route.Match

    /** The tab the bar highlights: the top-most tab in the stack (Settings sits on top of one). */
    val selectedTab: Route get() = entries.lastOrNull { it.isTab } ?: Route.Match

    /** The bar's tap on [tab]. Already there: nothing changes. */
    fun selectTab(tab: Route): NavStack {
        require(tab.isTab) { "$tab is not a tab" }
        return when {
            current == tab -> this
            tab == Route.Match -> NavStack()
            else -> NavStack(listOf(Route.Match, tab))
        }
    }

    /** Opens [route] on top of what is on screen (a route already in the stack moves to the top). */
    fun go(route: Route): NavStack =
        if (current == route) this else NavStack(entries.filter { it != route } + route)

    /** System Back: the stack without its top, or null when there is nothing to pop (the app leaves). */
    fun pop(): NavStack? = if (entries.size > 1) NavStack(entries.dropLast(1)) else null

    fun encode(): List<String> = entries.map { it.name }

    companion object {
        /** Reads what [encode] wrote; anything unreadable gives the start. */
        fun decode(names: List<String>): NavStack {
            val routes = names.mapNotNull { n -> Route.entries.firstOrNull { it.name == n } }
            return if (routes.isEmpty()) NavStack() else NavStack(routes)
        }
    }
}

/** One slot per kind ("iem", "headphone"): leaving a kind keeps its state, coming back restores it. */
class KindStates<T> {
    private val saved = mutableMapOf<String, T>()

    /** Stores [current] under [from] and returns what was kept for [to] (null the first time). */
    fun swap(from: String, current: T, to: String): T? {
        saved[from] = current
        return saved[to]
    }

    fun peek(kind: String): T? = saved[kind]
}

/** Where the Device screen's write can take its EQ from. */
enum class WriteSource(val label: String, val phrase: String) {
    EditorEq("Editor EQ", "Editor EQ"),
    IemFit("Last IEM fit", "last IEM fit"),
    HeadphoneFit("Last headphone fit", "last headphone fit"),
    Clipboard("Clipboard", "clipboard EQ"),
}

/** The fit source for [kind] ("iem" or "headphone"). */
fun fitSourceOf(kind: String): WriteSource = if (kind == "headphone") WriteSource.HeadphoneFit else WriteSource.IemFit

/** The sources that exist right now, in the selector's order. */
fun availableSources(editorHasBands: Boolean, fitKinds: Set<String>, clipboardHasText: Boolean): List<WriteSource> =
    buildList {
        if (editorHasBands) add(WriteSource.EditorEq)
        if ("iem" in fitKinds) add(WriteSource.IemFit)
        if ("headphone" in fitKinds) add(WriteSource.HeadphoneFit)
        if (clipboardHasText) add(WriteSource.Clipboard)
    }

/**
 * The source the write button uses: the one chosen (or handed over by the screen the user came from) if it still
 * exists, else the first that does (the editor's EQ comes first). Null when there is nothing to write.
 */
fun effectiveSource(chosen: WriteSource?, available: List<WriteSource>): WriteSource? =
    chosen?.takeIf { it in available } ?: available.firstOrNull()

/** "Write Editor EQ to Slot 1" (no slot: why not). */
fun writeButtonLabel(source: WriteSource?, slotName: String?): String = when {
    slotName == null -> "No slot can be written"
    source == null -> "Nothing to write yet"
    else -> "Write ${source.phrase} to $slotName"
}

/** The baseline the "More options" badge compares with: the engine's defaults, with the user's own saved ones on top. */
fun baselineSettings(d: Defaults): Settings = Settings(
    useShelves = d.shelves ?: true,
    smoothing = d.smooth ?: true,
    layerPrefs = d.layer ?: true,
)

/** The options inside "More options" that differ from [baseline], by name. */
fun changedMoreOptions(set: Settings, baseline: Settings = Settings()): List<String> = buildList {
    if (set.useShelves != baseline.useShelves) add("Shelf filters")
    if (set.smoothing != baseline.smoothing) add("Smooth first")
    if (set.agreement != baseline.agreement) add("Reviewer agreement")
    if (set.normMode != baseline.normMode || set.normHz != baseline.normHz) add("Level match")
    if (set.rigComp != baseline.rigComp) add("711 ↔ 5128")
    if (set.limits != baseline.limits) add("Advanced limits")
    if (set.prefs != baseline.prefs) add("Your preferences")
    if (set.layerPrefs != baseline.layerPrefs) add("Preference filters")
}

fun hasChangedMoreOptions(set: Settings, baseline: Settings = Settings()): Boolean =
    changedMoreOptions(set, baseline).isNotEmpty()

/** Whether the Fit button can run: both sides are chosen (a target curve counts as a target), the index is ready, nothing runs. */
fun canFit(sourceLoaded: Boolean, targetLoaded: Boolean, targetIsCurve: Boolean, indexReady: Boolean, fitting: Boolean): Boolean =
    sourceLoaded && (targetLoaded || targetIsCurve) && indexReady && !fitting

/** What the step 1 header says once both sides are chosen: "A → B". Null until then. */
fun pickSummary(source: String, target: String): String? =
    if (source.isBlank() || target.isBlank()) null else "$source → $target"
