package app.squigmatch.shared.match

import app.squigmatch.shared.Settings
import app.squigmatch.shared.settings.Defaults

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

// ---- Match page: sticky step headers and the graph thumbnail

/** The step a page item belongs to: the last step header at or before [index] in [keys] ("step1".."step3"), else null. */
fun stepAt(keys: List<String>, index: Int): Int? {
    var step: Int? = null
    for (i in 0..minOf(index, keys.lastIndex)) {
        val k = keys[i]
        if (k.length == 5 && k.startsWith("step")) k[4].digitToIntOrNull()?.let { step = it }
    }
    return step
}

/** The subsection name for the page item with key [key], or null when the step has only one part. */
fun subsectionOf(key: String?): String? = when (key) {
    "source" -> "What you have"
    "swap", "target" -> "What you want"
    "next" -> "Next steps"
    "export" -> "Export"
    else -> null
}

/** The sticky header's line for the first visible item: "2 Fit" or "3 Result · Next steps". Null before step 1. */
fun stickyLabel(keys: List<String>, index: Int, titles: Map<Int, String>): String? {
    val step = stepAt(keys, index) ?: return null
    val title = titles[step] ?: return null
    val sub = subsectionOf(keys.getOrNull(index))
    return if (sub == null) "$step $title" else "$step $title · $sub"
}

/** The tiny chart beside the gear is worth showing only when there is a source, a target or a result to draw. */
fun thumbnailVisible(chart: app.squigmatch.shared.chart.ChartData?): Boolean =
    chart != null && (chart.src != null || chart.tgt != null || chart.post != null)

/** The curves the thumbnail draws, in drawing order: target, source, then the result if there is one. */
fun thumbnailKeys(chart: app.squigmatch.shared.chart.ChartData?): List<String> {
    if (chart == null) return emptyList()
    return buildList {
        if (chart.tgt != null) add(app.squigmatch.shared.chart.SeriesKey.TARGET)
        if (chart.src != null) add(app.squigmatch.shared.chart.SeriesKey.SOURCE)
        if (chart.post != null) add(app.squigmatch.shared.chart.SeriesKey.POST)
    }
}

/**
 * [values] as points in a [w] x [h] box, x by log frequency over [freqs], y between [lo] and [hi] dB (top is hi),
 * thinned to about [maxPoints]. Non-finite values are skipped.
 */
fun thumbnailPoints(freqs: FloatArray, values: FloatArray, lo: Float, hi: Float, w: Float, h: Float, maxPoints: Int = 48): List<Pair<Float, Float>> {
    val n = minOf(freqs.size, values.size)
    if (n == 0) return emptyList()
    val step = maxOf(1, n / maxPoints)
    val logLo = kotlin.math.log10(app.squigmatch.shared.chart.FREQ_MIN)
    val logHi = kotlin.math.log10(app.squigmatch.shared.chart.FREQ_MAX)
    val span = if (hi > lo) hi - lo else 1f
    return (0 until n step step).mapNotNull { i ->
        val v = values[i]
        val f = freqs[i]
        if (!v.isFinite() || f <= 0f) return@mapNotNull null
        val x = ((kotlin.math.log10(f) - logLo) / (logHi - logLo)).coerceIn(0f, 1f) * w
        val y = (1f - ((v - lo) / span).coerceIn(0f, 1f)) * h
        x to y
    }
}
