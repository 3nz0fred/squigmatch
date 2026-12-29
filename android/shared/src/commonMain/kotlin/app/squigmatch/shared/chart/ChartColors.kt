package app.squigmatch.shared.chart

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private const val GRID_ALPHA = 0.5f
private const val CURSOR_ALPHA = 0.6f
private const val RAW_TARGET_ALPHA = 0.8f

/** Strength of the tint on every other sound region (onSurface at about 2%). */
private const val REGION_ALPHA = 0.02f

/** Tone-40-ish versions of the curve colours, for light surfaces. */
private val LIGHT_CURVES = ChartColors(
    target = Color(0xFFE07B00),
    source = Color(0xFF0B8FD1),
    post = Color(0xFF1E9A47),
    eq = Color(0xFF8B4CC4),
    error = Color(0xFFD23A2F),
)

/**
 * Colours of the response chart. The curves keep the PC app's hues (orange target, blue source, green
 * source + EQ, purple EQ, red error): light pastel tones on a dark surface, deeper tones on a light one so
 * they keep their contrast. Grid, labels and surfaces come from the Material colour scheme.
 */
data class ChartColors(
    val target: Color = Color(0xFFFFB95C),
    val source: Color = Color(0xFF7FD3FF),
    val post: Color = Color(0xFF7DDB8F),
    val eq: Color = Color(0xFFD7B3FF),
    val error: Color = Color(0xFFFFB4AB),
    val targetRaw: Color = Color.Gray,
    val grid: Color = Color.Gray.copy(alpha = GRID_ALPHA),
    val label: Color = Color.Gray,
    val cursor: Color = Color.Gray,
    val background: Color = Color.Black,
    val chip: Color = Color.DarkGray,
    val chipText: Color = Color.White,
    val regionTint: Color = Color.White.copy(alpha = REGION_ALPHA),
    /** The numbered band dots and the number on them; null: the EQ curve's colour and the background. */
    val marker: Color? = null,
    val onMarker: Color? = null,
) {
    val markerFill: Color get() = marker ?: eq
    val markerText: Color get() = if (marker == null) background else onMarker ?: background

    /** The curve colour for a [SeriesKey]. */
    fun forKey(key: String): Color = when (key) {
        SeriesKey.TARGET -> target
        SeriesKey.SOURCE -> source
        SeriesKey.POST -> post
        SeriesKey.EQ -> eq
        SeriesKey.ERROR -> error
        else -> label
    }

    /**
     * A copy with the curve colours in [overrides] (keyed by [SeriesKey]) replaced. Curves without an
     * override keep their colour.
     */
    fun withOverrides(overrides: Map<String, Color>): ChartColors = if (overrides.isEmpty()) this else copy(
        target = overrides[SeriesKey.TARGET] ?: target,
        source = overrides[SeriesKey.SOURCE] ?: source,
        post = overrides[SeriesKey.POST] ?: post,
        eq = overrides[SeriesKey.EQ] ?: eq,
        error = overrides[SeriesKey.ERROR] ?: error,
        marker = if (SeriesKey.EQ in overrides) null else marker,   // the dots follow a colour the user chose for the EQ
    )

    companion object {
        /** Fixed curve colours with grid, label and surface colours from [MaterialTheme.colorScheme]. */
        @Composable
        fun fromScheme(): ChartColors {
            val scheme = MaterialTheme.colorScheme
            val light = scheme.surface.luminance() > 0.5f
            val base = if (light) LIGHT_CURVES else ChartColors()
            return base.copy(
                targetRaw = scheme.onSurfaceVariant.copy(alpha = RAW_TARGET_ALPHA),
                grid = scheme.outlineVariant.copy(alpha = GRID_ALPHA),
                label = scheme.onSurfaceVariant,
                cursor = scheme.onSurface.copy(alpha = CURSOR_ALPHA),
                background = scheme.surfaceContainer,
                chip = scheme.surfaceContainerHighest,
                chipText = scheme.onSurface,
                regionTint = scheme.onSurface.copy(alpha = REGION_ALPHA),
            )
        }
    }
}
