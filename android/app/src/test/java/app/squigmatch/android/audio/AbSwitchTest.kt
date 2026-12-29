package app.squigmatch.android.audio

import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.eq.EqState
import app.squigmatch.shared.eq.EqLayer
import app.squigmatch.shared.eq.EqShapes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** Changing the EQ while it plays must not thump. */
class AbSwitchTest {
    private val sources = listOf(
        AbSource("pink", AbDsp.generate(AbDsp.Signal.PINK)),
        AbSource("60 Hz", FloatArray(AB_FS * 2) { (0.25 * sin(2 * PI * 60.0 * (it / 2) / AB_FS)).toFloat() }),
        AbSource("pad", AbDsp.generate(AbDsp.Signal.PAD)),
    )
    private val block = 1024
    private val lead = 30          // blocks before the change, for the filters to settle
    private val tail = 30

    private fun state(eq: EqState, src: AbSource): AbState {
        val shown = eq.followingPeak()
        return AbState.build(shown.outputBands, shown.preamp, src, AbMode.Eq, true)
    }

    private fun shape(id: String) = EqState(clipBase = 0.0, layer = EqLayer().withShape(id))
    private fun tone(id: String, v: Double) = EqState(clipBase = 0.0, layer = EqLayer().withTone(id, v))
    private fun one(b: EqBand) = EqState(listOf(b), 0.0, 0, clipBase = 0.0)

    private fun peak(x: FloatArray) = x.maxOf { abs(it) }

    /** The peak while playing [states] one after another, [gap] blocks apart, from the first change on. */
    private fun changing(states: List<AbState>, gap: Int): Float {
        val m = AbMixer().apply { level = 0.05; state = states[0] }
        val out = FloatArray(block * 2)
        repeat(lead) { m.render(out, block) }
        var top = 0f
        for (s in states.drop(1)) { m.state = s; repeat(gap) { m.render(out, block); top = maxOf(top, peak(out)) } }
        repeat(tail) { m.render(out, block); top = maxOf(top, peak(out)) }
        return top
    }

    private val steadyPeaks = HashMap<AbState, Float>()
    private fun steady(s: AbState): Float = steadyPeaks.getOrPut(s) {
        val m = AbMixer().apply { level = 0.05; state = s }
        val out = FloatArray(block * 2)
        repeat(lead) { m.render(out, block) }
        var top = 0f
        repeat(tail * 2) { m.render(out, block); top = maxOf(top, peak(out)) }
        top
    }

    /** dB over the louder of the steady states. */
    private fun over(states: List<AbState>, gap: Int = 8): Double =
        20.0 * log10(changing(states, gap).toDouble() / states.maxOf { steady(it) })

    private fun check(cases: List<Pair<String, List<EqState>>>, gap: Int = 8) {
        val bad = ArrayList<Pair<String, Double>>()
        for (src in sources) {
            val built = HashMap<EqState, AbState>()
            for ((name, eqs) in cases) {
                val db = over(eqs.map { e -> built.getOrPut(e) { state(e, src) } }, gap)
                if (db > 3.0) bad += "${src.name}: $name" to db
            }
        }
        val worst = bad.sortedByDescending { it.second }.take(8).joinToString("\n") { "%s %+.1f dB".format(it.first, it.second) }
        assertTrue(bad.isEmpty(), "${bad.size} changes thump:\n$worst")
    }

    @Test
    fun everyShapeToEveryShape() {
        val ids = EqShapes.library().shapes.map { it.id }
        check(ids.flatMap { a -> (ids - a).map { b -> "$a to $b" to listOf(shape(a), shape(b)) } })
    }

    @Test
    fun sliderJumpsUndoAndStartFrom() {
        val tones = EqShapes.library().tones.flatMap { t ->
            listOf(
                "${t.id} up" to listOf(tone(t.id, t.min), tone(t.id, t.max)),
                "${t.id} down" to listOf(tone(t.id, t.max), tone(t.id, t.min)),
            )
        }
        val strength = listOf("v", "bass_lift").map { id ->
            "$id strength" to listOf(shape(id).copy(layer = EqLayer(shape = id, strength = 0.0)), shape(id).copy(layer = EqLayer(shape = id, strength = 150.0)))
        }
        val bands = listOf(
            "low shelf gain" to listOf(one(EqBand("LSC", 105.0, -12.0, 0.7)), one(EqBand("LSC", 105.0, 12.0, 0.7))),
            "sharp peak gain" to listOf(one(EqBand("PK", 60.0, -12.0, 8.0)), one(EqBand("PK", 60.0, 12.0, 8.0))),
            "Q" to listOf(one(EqBand("PK", 60.0, 12.0, 0.4)), one(EqBand("PK", 60.0, 12.0, 10.0))),
            "frequency" to listOf(one(EqBand("PK", 8000.0, 12.0, 4.0)), one(EqBand("PK", 60.0, 12.0, 4.0))),
        )
        val start = EqState(List(10) { EqBand(if (it == 0) "LSC" else "PK", 30.0 * 2.0.pow(it.toDouble()), if (it % 2 == 0) 6.0 else -6.0, 1.4) }, -6.0, 0)
        val undo = listOf("undo" to listOf(shape("v"), start, shape("v")), "start from" to listOf(shape("bass_lift"), start))
        check(tones + strength + bands + undo)
    }

    @Test
    fun changesFasterThanTheCrossfadeDoNotThumpEither() {
        val many = EqShapes.library().shapes.map { it.id }
        check(listOf("quick switching" to (many + many.reversed()).map { shape(it) }), gap = 1)
    }

    @Test
    fun aFastDragKeepsTheSameVoice() {
        val src = sources[0]
        val m = AbMixer().apply { level = 0.05 }
        val out = FloatArray(block * 2)
        fun play(b: EqBand) { m.state = state(one(b), src); m.render(out, block) }
        // the whole frequency range in a quarter of a second
        for (i in 0..12) play(EqBand("PK", (20.0 * 1000.0.pow(i / 12.0)).coerceAtMost(20_000.0), 6.0, 1.4))
        // the whole gain range in the same time
        for (i in 0..10) play(EqBand("PK", 20_000.0, 6.0 - i * 1.8, 1.4))
        assertEquals(0, m.restarts)
        play(EqBand("LSC", 20_000.0, -12.0, 1.4))
        assertEquals(1, m.restarts)
    }
}
