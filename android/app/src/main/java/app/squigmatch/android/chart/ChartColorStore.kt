package app.squigmatch.android.chart

import app.squigmatch.shared.chart.CHART_SERIES
import app.squigmatch.shared.chart.SeriesKey

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

/**
 * Remembers the curve colours the user picked, in SharedPreferences "squigmatch_ui" under the key
 * "graph_colours", as "key=#AARRGGBB" pairs joined by ';' (keys are [SeriesKey] values). Entries that
 * cannot be read are skipped, so a damaged value just falls back to the defaults.
 */
object ChartColorStore {
    private const val PREFS = "squigmatch_ui"
    private const val KEY = "graph_colours"
    private val CURVE_KEYS = CHART_SERIES.map { it.key }.toSet()

    /** The saved overrides keyed by [SeriesKey]; empty when nothing is saved (every curve keeps its default). */
    fun load(context: Context): Map<String, Color> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyMap()
        return buildMap {
            for (entry in raw.split(';')) {
                val parts = entry.split('=', limit = 2)
                if (parts.size != 2 || parts[0] !in CURVE_KEYS) continue
                val argb = parts[1].removePrefix("#").toLongOrNull(16) ?: continue
                put(parts[0], Color(argb.toInt()))
            }
        }
    }

    /** Saves [colours] (keyed by [SeriesKey]) in place of any earlier choice. An empty map clears it. */
    fun save(context: Context, colours: Map<String, Color>) {
        val text = colours.entries
            .filter { it.key in CURVE_KEYS }
            .joinToString(";") { (key, colour) -> "$key=#${String.format(Locale.US, "%08X", colour.toArgb())}" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, text).apply()
    }
}
