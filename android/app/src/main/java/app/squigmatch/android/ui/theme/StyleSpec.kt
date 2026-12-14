package app.squigmatch.android.ui.theme

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/** A backdrop blob: its role (primary/secondary/tertiary) and centre / radius as fractions of the window. */
data class Blob(val role: String, val x: Double, val y: Double, val r: Double)

data class BackdropValues(
    val blobs: List<Blob>, val stops: List<Double>, val radiusBasis: String, val blurFactor: Double,
    val washCap: List<Double>,
) {
    /** Where the peak search starts for colourfulness [level] (0-3): the first stop, capped by wash_cap[level]. */
    fun peakStart(level: Int): Double = minOf(stops[0], washCap[level.coerceIn(0, washCap.size - 1)])
}

/** The knob's values: every key of styles.json's `knob` object, by its file name, plus typed readers. */
data class KnobValues(val values: Map<String, Double>) {
    private fun v(k: String) = values.getValue(k)
    val trackAlpha get() = v("track_alpha")
    val arcWidthPx get() = v("arc_width_px")
    val capTopAlpha get() = v("cap_top_alpha")
    val capBottomAlpha get() = v("cap_bottom_alpha")
    val designPx get() = v("design_px")
    val arcMinPx get() = v("arc_min_px")
    val arcRadius get() = v("arc_radius")
    val capRadius get() = v("cap_radius")
    val arcStartDeg get() = v("arc_start_deg")
    val arcSweepDeg get() = v("arc_sweep_deg")
    val trackLightFactor get() = v("track_light_factor")
    val capRimPx get() = v("cap_rim_px")
    val capRimAlphaDark get() = v("cap_rim_alpha_dark")
    val capRimAlphaLight get() = v("cap_rim_alpha_light")
    val hoverAlpha get() = v("hover_alpha")
    val dragAlpha get() = v("drag_alpha")
    val highlightAlpha get() = v("highlight_alpha")
    val highlightDy get() = v("highlight_dy")
    val highlightRx get() = v("highlight_rx")
    val highlightRy get() = v("highlight_ry")
    val pointerRadius get() = v("pointer_radius")
    val pointerDotPx get() = v("pointer_dot_px")
    val pointerDotMinPx get() = v("pointer_dot_min_px")
}

data class BallValues(val values: Map<String, Double>) {
    private fun v(k: String) = values.getValue(k)
    val fillAlpha get() = v("fill_alpha")
    val rimPx get() = v("rim_px")
    val highlightAlpha get() = v("highlight_alpha")
    val highlightX get() = v("highlight_x")
    val highlightY get() = v("highlight_y")
    val highlightRadius get() = v("highlight_radius")
    val disabledFillAlpha get() = v("disabled_fill_alpha")
    val rimAlphaDark get() = v("rim_alpha_dark")
    val rimAlphaLight get() = v("rim_alpha_light")
    val chipRimAlpha get() = v("chip_rim_alpha")
    val chipHighlightFactor get() = v("chip_highlight_factor")
}

data class GlassValues(
    val panelAlphaDark: Double, val panelAlphaLight: Double, val blurPx: Double, val radiusPx: Double,
    val edgeAlpha: Double, val topHighlightAlpha: Double, val shadowAlpha: Double, val shadowBlurPx: Double,
    val plotAlphaMin: Double, val chipAlphaMin: Double,
    val backdrop: BackdropValues, val knob: KnobValues, val ball: BallValues,
)

/** The visual styles and their shared values (squigmatch/data/styles.json, schema 1), validated like glass_spec.py. */
object StyleSpecs {
    const val CURRENT = "current"
    const val GLASS = "glass"
    const val FILE = "styles.json"

    /** User-facing label for a saved style id ("current" is shown as "Flat"). */
    fun styleLabel(style: String): String = if (style == GLASS) "Glass" else "Flat"

    private val KNOB_KEYS = listOf(
        "track_alpha", "arc_width_px", "cap_top_alpha", "cap_bottom_alpha", "design_px", "arc_min_px", "arc_radius",
        "cap_radius", "arc_start_deg", "arc_sweep_deg", "track_light_factor", "cap_rim_px", "cap_rim_alpha_dark",
        "cap_rim_alpha_light", "hover_alpha", "drag_alpha", "highlight_alpha", "highlight_dy", "highlight_rx",
        "highlight_ry", "pointer_radius", "pointer_dot_px", "pointer_dot_min_px",
    )
    private val BALL_KEYS = listOf(
        "fill_alpha", "rim_px", "highlight_alpha", "highlight_x", "highlight_y", "highlight_radius",
        "disabled_fill_alpha", "rim_alpha_dark", "rim_alpha_light", "chip_rim_alpha", "chip_highlight_factor",
    )

    /** A JSON number (not a string, not a boolean), as glass_spec._num. */
    private fun num(e: JsonElement?): Double? =
        if (e is JsonPrimitive && !e.isString) e.doubleOrNull else null

    private fun str(e: JsonElement?): String? = if (e is JsonPrimitive && e.isString) e.content else null

    private fun group(g: JsonObject, name: String, keys: List<String>): Map<String, Double>? {
        val sub = g[name] as? JsonObject ?: return null
        val out = LinkedHashMap<String, Double>()
        for ((k, e) in sub) num(e)?.let { out[k] = it }
        return if (keys.all { it in out }) out else null
    }

    private fun backdrop(e: JsonElement?): BackdropValues? {
        val b = e as? JsonObject ?: return null
        val blobsJson = b["blobs"] as? JsonArray ?: return null
        if (blobsJson.isEmpty()) return null
        val blobs = blobsJson.map { x ->
            val a = x as? JsonArray ?: return null
            if (a.size != 4) return null
            Blob(
                str(a[0]) ?: return null, num(a[1]) ?: return null, num(a[2]) ?: return null, num(a[3]) ?: return null,
            )
        }
        val stopsJson = b["stops"] as? JsonArray ?: return null
        if (stopsJson.size != 3) return null
        val stops = stopsJson.map { num(it) ?: return null }
        val capJson = b["wash_cap"] as? JsonArray ?: return null
        if (capJson.size != 4) return null
        val washCap = capJson.map { num(it) ?: return null }
        return BackdropValues(
            blobs, stops, str(b["radius_basis"]) ?: return null, num(b["blur_factor"]) ?: return null, washCap,
        )
    }

    /** The Glass values in [json], or null on any problem (bad JSON, schema other than 1, a missing or non-number key). */
    fun parse(json: String): GlassValues? {
        return try {
            val root = Json.parseToJsonElement(json) as? JsonObject ?: return null
            if (num(root["schema"]) != 1.0) return null
            val g = root["styles"]?.jsonObject?.get(GLASS) as? JsonObject ?: return null
            fun n(k: String) = num(g[k])
            val knob = group(g, "knob", KNOB_KEYS) ?: return null
            val ball = group(g, "ball", BALL_KEYS) ?: return null
            GlassValues(
                n("panel_alpha_dark") ?: return null, n("panel_alpha_light") ?: return null,
                n("blur_px") ?: return null, n("radius_px") ?: return null, n("edge_alpha") ?: return null,
                n("top_highlight_alpha") ?: return null, n("shadow_alpha") ?: return null,
                n("shadow_blur_px") ?: return null, n("plot_alpha_min") ?: return null,
                n("chip_alpha_min") ?: return null,
                backdrop(g["backdrop"]) ?: return null, KnobValues(knob), BallValues(ball),
            )
        } catch (e: Exception) {
            null
        }
    }
}
