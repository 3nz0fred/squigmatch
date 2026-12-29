package app.squigmatch.shared.eq

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow
import kotlin.random.Random

/** The peak search against a far denser one, and an opt-in timing of one slider step. */
class EqSpeedTest {
    private val rates = listOf(44_100.0, 48_000.0, 96_000.0)

    /** 100 000 log-spaced points, DC and the centres, then the best 40 searched again closely. */
    private fun densePeak(bands: List<SharedEqBand>, fs: Double): Double {
        val coeffs = bands.map { SharedBiquad.coefficients(it, fs) }
        fun at(f: Double) = coeffs.sumOf { SharedBiquad.responseDb(it, f, fs) }
        val n = 100_000
        val freqs = (DoubleArray(n) { 1.0 * (fs / 2.0).pow(it / (n - 1.0)) } + doubleArrayOf(0.0) + bands.map { it.fc }.toDoubleArray())
            .apply { sort() }
        val resp = DoubleArray(freqs.size) { at(freqs[it]) }
        var best = resp.max()
        val tops = resp.indices.filter { resp[it] >= resp[maxOf(it - 1, 0)] && resp[it] >= resp[minOf(it + 1, resp.lastIndex)] }
            .sortedByDescending { resp[it] }.take(40)
        for (i in tops) {
            val lo = freqs[maxOf(i - 1, 0)]
            val hi = freqs[minOf(i + 1, freqs.lastIndex)]
            for (k in 0..200) best = maxOf(best, at(lo + (hi - lo) * k / 200.0))
        }
        return best
    }

    private fun randomBands(r: Random): List<SharedEqBand> = List(r.nextInt(1, 21)) {
        SharedEqBand(
            type = EQ_BAND_TYPES[if (r.nextInt(4) == 0) r.nextInt(1, 3) else 0],
            fc = 20.0 * 1000.0.pow(r.nextDouble()),
            gain = r.nextDouble(-12.0, 12.0),
            q = 0.3 * (if (r.nextInt(5) == 0) 100.0 else 20.0).pow(r.nextDouble()),
        )
    }

    @Test fun thePeakIsWithinAThousandthOfADbOfADenseSearch() {
        val r = Random(7)
        repeat(60) { case ->
            val bands = randomBands(r)
            for (fs in rates) {
                val dense = densePeak(bands, fs)
                val got = eqCurvePeakDb(bands, fs)
                assertTrue(got >= dense - 0.001 && got <= dense + 0.001, "case $case at $fs: $got, dense $dense, $bands")
            }
        }
    }

    /** Set SQUIGMATCH_EQ_TIMING=1 to run; the figures are in the test report's output. */
    @Test fun timeOfOneSliderStep() {
        assumeTrue(System.getenv("SQUIGMATCH_EQ_TIMING") != null)
        val own = List(12) { SharedEqBand("PK", 30.0 * 1.75.pow(it), if (it % 2 == 0) 3.0 else -3.0, 2.0) }
        val layer = EqLayer().withShape("big_v").withStrength(150.0).withTone("bass", 8.0).withTone("low_volume", 8.0).withTone("tilt", -4.0)
        val session = SharedEqSession(SharedEqState(own, layer = layer, clipBase = 0.0))
        val lib = EqShapes.library()
        var sink = 0.0
        fun rest() {
            session.followPeak()
            val s = session.state
            sink += s.outputBands.size + s.preamp + s.peakDb()
            for (shape in lib.shapes) if (s.shapeFits(shape.id)) sink += 1
            for (tone in lib.tones) if (s.toneFits(tone.id)) sink += 1
        }
        fun time(name: String, step: (Int) -> Unit) {
            session.beginEdit()
            repeat(400) { step(it); rest() }
            val times = DoubleArray(400) { val t = System.nanoTime(); step(it); rest(); (System.nanoTime() - t) / 1e6 }
            session.endEdit()
            times.sort()
            println("EQ timing, $name: median %.3f ms, 95th %.3f ms".format(times[200], times[380]))
        }
        time("slider step") { session.setStrength(150.0 - (it % 50) * 0.1) }
        time("own band drag") { i -> session.edit(0) { it.copy(gain = 3.0 + (i % 50) * 0.05) } }
        assertTrue(sink != 0.0)
    }
}
