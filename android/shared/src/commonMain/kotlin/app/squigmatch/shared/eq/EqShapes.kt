package app.squigmatch.shared.eq

import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.readBundledText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** Shared EQ shapes library read directly from `squigmatch/data/eq_shapes.json` (matches `squigmatch/eq_shapes.py`). */
@Serializable
data class EqShapeAmountPreset(val id: String, val label: String, val db: Double)

@Serializable
data class EqShapeFilterRecipe(val type: String, val fc: Double, val factor: Double, val q: Double)

@Serializable
data class EqShapeSpec(
    val id: String,
    val label: String,
    val reversible: Boolean = false,
    val filters: List<EqShapeFilterRecipe> = emptyList(),
)

@Serializable
data class EqShapePreset(
    val id: String,
    val label: String,
    val shapes: List<String> = emptyList(),
    val amount: Double = 4.0,
    val reverse: Boolean = false,
)

/** One filter of a shape, as dB at 100 % strength. */
@Serializable
data class EqShapeFilter(val type: String, val fc: Double, val db: Double, val q: Double)

@Serializable
data class EqLayerShape(val id: String, val label: String, val line: String, val filters: List<EqShapeFilter> = emptyList())

/** One filter of a tone slider: its gain is the slider's value times [factor]. */
@Serializable
data class EqToneFilter(val type: String, val fc: Double, val q: Double, val factor: Double)

@Serializable
data class EqTone(val id: String, val label: String, val min: Double, val max: Double, val filters: List<EqToneFilter> = emptyList())

@Serializable
data class EqShapeLibrary(
    val version: Int = 1,
    @SerialName("amount_presets") val amountPresets: List<EqShapeAmountPreset> = emptyList(),
    @SerialName("default_amount_db") val defaultAmountDb: Double = 4.0,
    @SerialName("range_shapes") val rangeShapes: List<EqShapeSpec> = emptyList(),
    @SerialName("overall_shapes") val overallShapes: List<EqShapeSpec> = emptyList(),
    val presets: List<EqShapePreset> = emptyList(),
    /** The layer's shapes and tone sliders, in the order shown. */
    val shapes: List<EqLayerShape> = emptyList(),
    val tones: List<EqTone> = emptyList(),
) {
    fun shape(id: String): EqLayerShape? = shapes.firstOrNull { it.id == id }
    fun tone(id: String): EqTone? = tones.firstOrNull { it.id == id }

    fun byId(id: String): EqShapeSpec? =
        rangeShapes.firstOrNull { it.id == id } ?: overallShapes.firstOrNull { it.id == id }
}

data class EqShapeDeviceLimits(
    val shelves: Boolean = true,
    val minFreq: Double = EQ_FC_MIN,
    val maxFreq: Double = EQ_FC_MAX,
    val maxBoostDb: Double = EQ_GAIN_LIMIT,
    val maxCutDb: Double = -EQ_GAIN_LIMIT,
    val minQ: Double = EQ_Q_MIN,
    val maxQ: Double = EQ_Q_MAX,
    val maxBands: Int = EQ_MAX_BANDS,
    /** A device's shelves may take less than its peak filters. */
    val shelfMaxBoostDb: Double = maxBoostDb,
    val shelfMaxCutDb: Double = maxCutDb,
    val shelfMinQ: Double = minQ,
    val shelfMaxQ: Double = maxQ,
)

object EqShapes {
    private val cached: EqShapeLibrary by lazy {
        runCatching { EngineJson.json.decodeFromString<EqShapeLibrary>(readBundledText("eq_shapes.json")) }
            .getOrElse { defaultFallback() }
    }

    fun library(): EqShapeLibrary = cached

    /** Produces the exact same bands as `squigmatch/eq_shapes.py:shape_bands()`. */
    fun buildBands(
        shapes: Collection<String>,
        amount: Double = 4.0,
        reverse: Boolean = false,
        limits: EqShapeDeviceLimits = EqShapeDeviceLimits(),
    ): List<SharedEqBand> {
        val lib = library()
        val amt = amount.coerceIn(0.5, 15.0)
        val out = mutableListOf<SharedEqBand>()
        for (sid in shapes) {
            val spec = lib.byId(sid) ?: continue
            val sign = if (reverse && spec.reversible) -1.0 else 1.0
            for (rec in spec.filters) {
                val ftype = rec.type.uppercase()
                val rawGain = round(amt * rec.factor * sign * 100.0) / 100.0
                out += fitFilter(ftype, rec.fc, rawGain, rec.q, limits).first
            }
        }
        return if (limits.maxBands > 0) out.take(limits.maxBands) else out
    }

    /**
     * One filter as [limits] take it: a peak stand-in for a shelf they can't do, then clamped. The flag says whether that
     * changed it. Matches `_fit_filter` in eq_shapes.py.
     */
    internal fun fitFilter(ftype: String, fc: Double, gain: Double, q: Double, limits: EqShapeDeviceLimits): Pair<SharedEqBand, Boolean> {
        val standIn = !limits.shelves && (ftype == "LSC" || ftype == "HSC")
        val (type, f, width) = if (!standIn) {
            Triple(ftype, fc, q)
        } else if (ftype == "LSC") {
            Triple("PK", max(20.0, min(fc * 0.5, 120.0)), 0.55)
        } else {
            Triple("PK", min(18000.0, max(fc * 1.6, 8000.0)), 0.55)
        }
        val shelf = type == "LSC" || type == "HSC"
        val clampedFc = f.coerceIn(limits.minFreq, limits.maxFreq)
        val clampedGain = gain.coerceIn(
            if (shelf) limits.shelfMaxCutDb else limits.maxCutDb, if (shelf) limits.shelfMaxBoostDb else limits.maxBoostDb,
        )
        val clampedQ = width.coerceIn(if (shelf) limits.shelfMinQ else limits.minQ, if (shelf) limits.shelfMaxQ else limits.maxQ)
        val band = SharedEqBand(
            type = type,
            fc = round(clampedFc * 10.0) / 10.0,
            gain = round(clampedGain * 100.0) / 100.0,
            q = round(clampedQ * 1000.0) / 1000.0,
        )
        return band to (standIn || clampedFc != f || clampedGain != gain || clampedQ != width)
    }

    /** The shapes that don't fit whole in [limits]' band count (by label), and how many bands that drops. */
    fun leftOut(shapes: Collection<String>, limits: EqShapeDeviceLimits): Pair<Int, List<String>> {
        var bands = 0
        val labels = shapes.mapNotNull { library().byId(it) }.filter { spec ->
            bands += spec.filters.size
            limits.maxBands > 0 && bands > limits.maxBands
        }.map { it.label }
        return (if (limits.maxBands > 0) max(0, bands - limits.maxBands) else 0) to labels
    }

    internal fun defaultFallback() = EqShapeLibrary(
        version = 2,
        amountPresets = listOf(
            EqShapeAmountPreset("subtle", "Subtle", 2.0),
            EqShapeAmountPreset("moderate", "Moderate", 4.0),
            EqShapeAmountPreset("strong", "Strong", 7.0),
            EqShapeAmountPreset("extreme", "Extreme", 10.0),
        ),
        rangeShapes = listOf(
            EqShapeSpec("sub_bass", "Sub-bass", true, listOf(EqShapeFilterRecipe("LSC", 50.0, 1.0, 0.707))),
            EqShapeSpec("bass", "Bass", true, listOf(EqShapeFilterRecipe("LSC", 110.0, 1.0, 0.707))),
            EqShapeSpec("male_vocals", "Male vocals", true, listOf(EqShapeFilterRecipe("PK", 220.0, 0.65, 1.1), EqShapeFilterRecipe("PK", 1400.0, 0.75, 1.3))),
            EqShapeSpec("female_vocals", "Female vocals", true, listOf(EqShapeFilterRecipe("PK", 2600.0, 0.85, 1.2), EqShapeFilterRecipe("PK", 5000.0, 0.55, 1.6))),
            EqShapeSpec("treble", "Treble", true, listOf(EqShapeFilterRecipe("HSC", 4500.0, 1.0, 0.707))),
            EqShapeSpec("air", "Air", true, listOf(EqShapeFilterRecipe("HSC", 11000.0, 1.0, 0.707))),
        ),
        overallShapes = listOf(
            EqShapeSpec("v", "V", false, listOf(EqShapeFilterRecipe("LSC", 100.0, 0.9, 0.707), EqShapeFilterRecipe("PK", 1000.0, -0.55, 0.85), EqShapeFilterRecipe("HSC", 6000.0, 0.85, 0.707))),
            EqShapeSpec("strong_v", "Strong V", false, listOf(EqShapeFilterRecipe("LSC", 105.0, 1.25, 0.707), EqShapeFilterRecipe("PK", 1000.0, -0.8, 0.8), EqShapeFilterRecipe("HSC", 5500.0, 1.15, 0.707))),
            EqShapeSpec("w", "W", false, listOf(EqShapeFilterRecipe("LSC", 95.0, 0.85, 0.707), EqShapeFilterRecipe("PK", 450.0, -0.55, 1.2), EqShapeFilterRecipe("PK", 2500.0, 0.7, 1.3), EqShapeFilterRecipe("PK", 6000.0, -0.45, 1.8), EqShapeFilterRecipe("HSC", 11000.0, 0.8, 0.707))),
            EqShapeSpec("l", "L", false, listOf(EqShapeFilterRecipe("LSC", 110.0, 1.0, 0.707), EqShapeFilterRecipe("HSC", 5000.0, -0.5, 0.707))),
            EqShapeSpec("warm_tilt", "Warm tilt", false, listOf(EqShapeFilterRecipe("LSC", 200.0, 0.7, 0.5), EqShapeFilterRecipe("HSC", 3000.0, -0.65, 0.5))),
            EqShapeSpec("bright_tilt", "Bright tilt", false, listOf(EqShapeFilterRecipe("LSC", 200.0, -0.65, 0.5), EqShapeFilterRecipe("HSC", 3000.0, 0.7, 0.5))),
        ),
        presets = listOf(
            EqShapePreset("bass_head", "Bass head", listOf("sub_bass", "bass"), 5.0, false),
            EqShapePreset("vocal_focus", "Vocal focus", listOf("male_vocals", "female_vocals"), 4.0, false),
            EqShapePreset("fun_v", "Fun V", listOf("v"), 5.0, false),
            EqShapePreset("detail", "Detail", listOf("treble", "air"), 4.0, false),
            EqShapePreset("laid_back", "Laid back", listOf("warm_tilt", "air"), 3.5, false),
            EqShapePreset("club", "Club", listOf("sub_bass", "strong_v"), 4.5, false),
        ),
        shapes = listOf(
            EqLayerShape("flat", "Flat", "No change"),
            EqLayerShape("bass_lift", "Bass lift", "More bass", listOf(
                EqShapeFilter("LSC", 105.0, 5.0, 0.7),
            )),
            EqLayerShape("deep_bass", "Deep bass", "Lifts only the lowest notes", listOf(
                EqShapeFilter("LSC", 50.0, 5.0, 0.707),
            )),
            EqLayerShape("less_boom", "Less boom", "Trims the upper bass", listOf(
                EqShapeFilter("PK", 150.0, -3.0, 1.0),
            )),
            EqLayerShape("warm", "Warm", "Fuller low end, softer top", listOf(
                EqShapeFilter("LSC", 200.0, 2.8, 0.5),
                EqShapeFilter("HSC", 3000.0, -2.6, 0.5),
            )),
            EqLayerShape("bright", "Bright", "Leaner low end, more top", listOf(
                EqShapeFilter("LSC", 200.0, -2.6, 0.5),
                EqShapeFilter("HSC", 3000.0, 2.8, 0.5),
            )),
            EqLayerShape("clear_voices", "Clear voices", "Voices come forward", listOf(
                EqShapeFilter("PK", 1400.0, 2.0, 1.0),
                EqShapeFilter("PK", 2750.0, 3.0, 1.2),
            )),
            EqLayerShape("softer_mids", "Softer upper mids", "Takes the edge off voices and guitars", listOf(
                EqShapeFilter("PK", 3000.0, -3.0, 1.5),
            )),
            EqLayerShape("softer_s", "Softer S sounds", "Softens \"s\" and \"t\" sounds", listOf(
                EqShapeFilter("PK", 7000.0, -4.0, 3.0),
            )),
            EqLayerShape("more_air", "More air", "Lifts the very top", listOf(
                EqShapeFilter("HSC", 11000.0, 4.0, 0.707),
            )),
            EqLayerShape("v", "V", "More bass and treble, less middle", listOf(
                EqShapeFilter("LSC", 100.0, 4.5, 0.707),
                EqShapeFilter("PK", 1000.0, -2.75, 0.85),
                EqShapeFilter("HSC", 6000.0, 4.25, 0.707),
            )),
            EqLayerShape("big_v", "Big V", "A stronger V", listOf(
                EqShapeFilter("LSC", 105.0, 6.25, 0.707),
                EqShapeFilter("PK", 1000.0, -4.0, 0.8),
                EqShapeFilter("HSC", 5500.0, 5.75, 0.707),
            )),
            EqLayerShape("w", "W", "Lifts bass, upper mids and top", listOf(
                EqShapeFilter("LSC", 95.0, 3.4, 0.707),
                EqShapeFilter("PK", 450.0, -2.2, 1.2),
                EqShapeFilter("PK", 2500.0, 2.8, 1.3),
                EqShapeFilter("PK", 6000.0, -1.8, 1.8),
                EqShapeFilter("HSC", 11000.0, 3.2, 0.707),
            )),
            EqLayerShape("l", "L", "More bass, gentler treble", listOf(
                EqShapeFilter("LSC", 110.0, 4.0, 0.707),
                EqShapeFilter("HSC", 5000.0, -2.0, 0.707),
            )),
        ),
        tones = listOf(
            EqTone("tilt", "Tilt", -4.0, 4.0, listOf(
                EqToneFilter("LSC", 125.0, 0.4, -1.0),
                EqToneFilter("HSC", 6300.0, 0.4, 1.0),
            )),
            EqTone("bass", "Bass", -8.0, 8.0, listOf(
                EqToneFilter("LSC", 105.0, 0.7, 1.0),
            )),
            EqTone("warmth", "Warmth", -4.0, 4.0, listOf(
                EqToneFilter("PK", 250.0, 0.7, 1.0),
            )),
            EqTone("voices", "Voices", -4.0, 4.0, listOf(
                EqToneFilter("PK", 2750.0, 1.0, 1.0),
            )),
            EqTone("treble", "Treble", -6.0, 6.0, listOf(
                EqToneFilter("HSC", 4500.0, 0.7, 1.0),
            )),
            EqTone("low_volume", "Low volume", 0.0, 8.0, listOf(
                EqToneFilter("LSC", 100.0, 0.7, 1.0),
                EqToneFilter("HSC", 10000.0, 0.7, 0.4),
            )),
        ),
    )
}
