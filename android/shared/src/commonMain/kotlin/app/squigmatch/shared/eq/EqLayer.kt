package app.squigmatch.shared.eq

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.round

// The layer: one shape and the tone sliders on top of the user's own bands. Pure Kotlin; matches layer_bands() in
// squigmatch/eq_shapes.py.

const val EQ_SHAPE_FLAT = "flat"
const val EQ_STRENGTH_MAX = 150.0
/** The most the layer's own curve may boost; above it every gain of the layer is scaled down together. */
const val EQ_LAYER_MAX_BOOST = 12.0
/** Shelf gains can add up to exactly the cap; this keeps that on the same side here and in Python. */
private const val CAP_SLACK = 1e-6

/** What is chosen. Make changes with [withShape], [withStrength] and [withTone], which keep it in range. */
data class EqLayer(
    val shape: String = EQ_SHAPE_FLAT,
    /** Percent of the shape, 0 to 150. */
    val strength: Double = 100.0,
    /** Slider values in dB by tone id; a slider in the middle is left out. */
    val tones: Map<String, Double> = emptyMap(),
) {
    val isEmpty: Boolean get() = shape == EQ_SHAPE_FLAT && tones.isEmpty()
    fun tone(id: String): Double = tones[id] ?: 0.0

    /** A newly chosen shape starts at 100 %; an unknown id means Flat. */
    fun withShape(id: String): EqLayer {
        val known = if (EqShapes.library().shape(id) != null) id else EQ_SHAPE_FLAT
        return if (known == shape) this else copy(shape = known, strength = 100.0)
    }

    fun withStrength(percent: Double): EqLayer =
        if (shape == EQ_SHAPE_FLAT || !percent.isFinite()) this else copy(strength = percent.coerceIn(0.0, EQ_STRENGTH_MAX))

    fun withTone(id: String, value: Double): EqLayer {
        val tone = EqShapes.library().tone(id) ?: return this
        val v = if (value.isFinite()) value.coerceIn(tone.min, tone.max) else 0.0
        // kept in the library's order, so equal choices give equal bands
        val next = EqShapes.library().tones.mapNotNull { t ->
            val x = if (t.id == id) v else tones[t.id] ?: 0.0
            if (x == 0.0) null else t.id to x
        }.toMap()
        return copy(tones = next)
    }
}

/** The layer as bands. */
data class EqLayerBands(
    /** No 0 dB filters. Never cut short by the device's band count. */
    val bands: List<SharedEqBand> = emptyList(),
    /** The device could not take them as written (no shelves, or a limit). */
    val approximate: Boolean = false,
    /** "Boost limited to +12 dB". */
    val limited: Boolean = false,
    /** What every gain was multiplied by. */
    val scale: Double = 1.0,
)

private class Raw(val type: String, val fc: Double, val gain: Double, val q: Double)

/** The chosen filters before the cap and the device. */
private fun rawFilters(layer: EqLayer): List<Raw> {
    val lib = EqShapes.library()
    val raw = mutableListOf<Raw>()
    lib.shape(layer.shape)?.filters?.forEach { raw += Raw(it.type, it.fc, it.db * layer.strength / 100.0, it.q) }
    for (tone in lib.tones) {
        val value = layer.tone(tone.id)
        tone.filters.forEach { raw += Raw(it.type, it.fc, it.factor * value, it.q) }
    }
    return raw
}

/** Every gain times [k], as the device takes it, without the 0 dB ones; the flag says whether the device changed any. */
private fun build(raw: List<Raw>, k: Double, limits: EqShapeDeviceLimits): Pair<List<SharedEqBand>, Boolean> {
    var approximate = false
    val out = raw.mapNotNull { r ->
        val (band, changed) = EqShapes.fitFilter(r.type, r.fc, round(r.gain * k * 100.0) / 100.0, r.q, limits)
        if (band.gain == 0.0) null else band.also { approximate = approximate || changed }
    }
    return out to approximate
}

/** How many bands [layer] takes, without working out the cap (which scales gains but drops no band worth counting). */
internal fun eqLayerCount(layer: EqLayer, limits: EqShapeDeviceLimits): Int =
    if (layer.isEmpty) 0 else build(rawFilters(layer), 1.0, limits).first.size

private val lastLayer = EqLast<Pair<EqLayer, EqShapeDeviceLimits>, EqLayerBands>()

fun eqLayerBands(layer: EqLayer, limits: EqShapeDeviceLimits = EqShapeDeviceLimits()): EqLayerBands =
    if (layer.isEmpty) EqLayerBands() else lastLayer.get(layer to limits) { capped(layer, limits) }

private fun capped(layer: EqLayer, limits: EqShapeDeviceLimits): EqLayerBands {
    val raw = rawFilters(layer)
    var scale = 1.0
    var built = build(raw, scale, limits)
    val limited = eqGoesAbove(built.first, EQ_LAYER_MAX_BOOST + CAP_SLACK)
    if (limited) {
        var lo = 0.0
        var hi = 1.0
        repeat(30) {
            val mid = (lo + hi) / 2.0
            if (eqGoesAbove(build(raw, mid, limits).first, EQ_LAYER_MAX_BOOST + CAP_SLACK)) hi = mid else lo = mid
        }
        scale = lo
        built = build(raw, scale, limits)
    }
    return EqLayerBands(built.first, built.second, limited, scale)
}

/**
 * What leaves the editor: the user's own bands, then the layer's. Own flat or switched-off bands stay behind, unless that
 * would leave nothing: an all-flat EQ leaves as it is.
 */
fun eqOutputBands(own: List<SharedEqBand>, layer: List<SharedEqBand>): List<SharedEqBand> {
    val out = own.filter { it.enabled && it.gain != 0.0 } + layer.filter { it.gain != 0.0 }
    return out.ifEmpty { own }
}

/** For the saved state; null when there is nothing to save. */
fun EqLayer.toJson(): JsonElement? = if (isEmpty) null else buildJsonObject {
    put("shape", shape)
    put("strength", strength)
    put("tones", JsonObject(tones.mapValues { JsonPrimitive(it.value) }))
}

/** Reads a saved layer. Anything damaged (wrong type, NaN, unknown id, out of range) falls back safely, never throws. */
fun eqLayerFromJson(element: JsonElement?): EqLayer {
    val o = element as? JsonObject ?: return EqLayer()
    fun number(e: JsonElement?): Double? = (e as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
    var layer = EqLayer().withShape((o["shape"] as? JsonPrimitive)?.content.orEmpty())
    number(o["strength"])?.let { layer = layer.withStrength(it) }
    (o["tones"] as? JsonObject)?.forEach { (id, value) -> number(value)?.let { layer = layer.withTone(id, it) } }
    return layer
}
