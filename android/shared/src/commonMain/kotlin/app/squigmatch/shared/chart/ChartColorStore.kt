package app.squigmatch.shared.chart

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.platform.SettingsStore
import java.util.Locale

/**
 * Remembers the curve colours the user picked, in the settings file "squigmatch_ui" (Android's SharedPreferences file of that
 * name, the same key and format as before) under the key "graph_colours", as "key=#AARRGGBB" pairs joined by ';' (keys are
 * [SeriesKey] values). [writer] is where the save runs when it must stay off the caller's thread (the desktop's file write must
 * not run on the window thread); a write that fails is dropped, the colours stay in use until the app closes. Entries that cannot be read are skipped, so a damaged value just falls back to the defaults.
 */
class ChartColorStore(private val store: SettingsStore, private val writer: java.util.concurrent.Executor? = null) {
    /** The saved overrides keyed by [SeriesKey]; empty when nothing is saved (every curve keeps its default). */
    fun load(): Map<String, Color> {
        val raw = store.getString(KEY) ?: return emptyMap()
        return buildMap {
            for (entry in raw.split(';')) {
                val parts = entry.split('=', limit = 2)
                if (parts.size != 2 || parts[0] !in CURVE_KEYS) continue
                val argb = parts[1].removePrefix("#").toLongOrNull(16) ?: continue
                put(parts[0], Color(argb.toInt()))
            }
        }
    }

    /** An explicit reset is a saved choice too. */
    val hasSavedChoice: Boolean get() = store.contains(KEY)

    private fun encode(colours: Map<String, Color>) = colours.entries
        .filter { it.key in CURVE_KEYS }
        .joinToString(";") { (key, colour) -> "$key=#${String.format(Locale.US, "%08X", colour.toArgb())}" }

    /** Startup import runs before the UI opens. Propagate failures so the import can retry. */
    fun importIfUnset(colours: Map<String, Color>) {
        if (!hasSavedChoice && colours.isNotEmpty()) store.putString(KEY, encode(colours))
    }

    /** Saves [colours] (keyed by [SeriesKey]) in place of any earlier choice. An empty map clears it. */
    fun save(colours: Map<String, Color>) {
        val text = encode(colours)
        val write = { try { store.putString(KEY, text) } catch (_: Exception) { /* the colour stays in use; only the saving failed */ } }
        writer?.execute(write) ?: write()
    }

    companion object {
        /** The settings file the colours are kept in (Android: the SharedPreferences file of this name). */
        const val FILE = "squigmatch_ui"
        private const val KEY = "graph_colours"
        private val CURVE_KEYS = CHART_SERIES.map { it.key }.toSet()
    }
}
