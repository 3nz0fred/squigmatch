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

@Serializable
data class EqShapeLibrary(
    val version: Int = 1,
    @SerialName("amount_presets") val amountPresets: List<EqShapeAmountPreset> = emptyList(),
    @SerialName("default_amount_db") val defaultAmountDb: Double = 4.0,
    @SerialName("range_shapes") val rangeShapes: List<EqShapeSpec> = emptyList(),
    @SerialName("overall_shapes") val overallShapes: List<EqShapeSpec> = emptyList(),
    val presets: List<EqShapePreset> = emptyList(),
) {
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
                val (type, fc, q) = if (!limits.shelves && (ftype == "LSC" || ftype == "HSC")) {
                    if (ftype == "LSC") Triple("PK", max(20.0, min(rec.fc * 0.5, 120.0)), 0.55)
                    else Triple("PK", min(18000.0, max(rec.fc * 1.6, 8000.0)), 0.55)
                } else {
                    Triple(ftype, rec.fc, rec.q)
                }
                out += SharedEqBand(
                    type = type,
                    fc = round(fc.coerceIn(limits.minFreq, limits.maxFreq) * 10.0) / 10.0,
                    gain = round(rawGain.coerceIn(limits.maxCutDb, limits.maxBoostDb) * 100.0) / 100.0,
                    q = round(q.coerceIn(limits.minQ, limits.maxQ) * 1000.0) / 1000.0,
                )
            }
        }
        return if (limits.maxBands > 0) out.take(limits.maxBands) else out
    }

    private fun defaultFallback() = EqShapeLibrary(
        amountPresets = listOf(
            EqShapeAmountPreset("subtle", "Subtle", 2.0),
            EqShapeAmountPreset("moderate", "Moderate", 4.0),
            EqShapeAmountPreset("strong", "Strong", 7.0),
            EqShapeAmountPreset("extreme", "Extreme", 10.0),
        ),
        rangeShapes = listOf(
            EqShapeSpec("sub_bass", "Sub-bass", true, listOf(EqShapeFilterRecipe("LSC", 50.0, 1.0, 0.707))),
            EqShapeSpec("bass", "Bass", true, listOf(EqShapeFilterRecipe("LSC", 110.0, 1.0, 0.707))),
            EqShapeSpec("treble", "Treble", true, listOf(EqShapeFilterRecipe("HSC", 4500.0, 1.0, 0.707))),
            EqShapeSpec("air", "Air", true, listOf(EqShapeFilterRecipe("HSC", 11000.0, 1.0, 0.707))),
        ),
    )
}
