package app.squigmatch.android.audio

import app.squigmatch.android.eq.EqBand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class AbMixerTest {
    private val tone = AbSource("tone", FloatArray(48000 * 2) { (0.5 * sin(2 * PI * 1000.0 * (it / 2) / AB_FS)).toFloat() })

    /** Renders [blocks] blocks of 512 frames and returns the last block's interleaved samples. */
    private fun run(mixer: AbMixer, blocks: Int = 12): FloatArray {
        val out = FloatArray(1024)
        repeat(blocks) { mixer.render(out, 512) }
        return out
    }

    private fun mixer(state: AbState) = AbMixer().apply { level = 1.0; this.state = state }

    @Test
    fun differenceOfIdenticalPathsIsSilent() {
        val m = mixer(AbState.build(emptyList(), 0.0, tone, AbMode.Difference, true))
        assertTrue(run(m).all { it == 0f })
    }

    @Test
    fun differenceIsNotSilentWithAnEq() {
        val eq = listOf(EqBand("PK", 1000.0, 6.0, 1.0))
        val m = mixer(AbState.build(eq, 0.0, tone, AbMode.Difference, true))
        assertTrue(run(m).maxOf { abs(it) } > 0.1f)
    }

    @Test
    fun eqWithNoBandsIsTheSourceTimesPreamp() {
        val m = mixer(AbState.build(emptyList(), -6.0, tone, AbMode.Eq, true))
        val out = run(m, 12)
        val gain = 10.0.pow(-6.0 / 20.0)
        // 12 blocks of 512 frames played: the last block starts at frame 11 * 512
        for (i in 0 until 512) assertEquals(tone.frames[2 * (11 * 512 + i)] * gain, out[2 * i].toDouble(), 1e-5)
    }

    @Test
    fun bypassIsLoudnessMatchedToTheEqPath() {
        // flat EQ with -6 dB preamp: the EQ path is 6 dB down, so matched bypass must come out 6 dB down too
        val on = run(mixer(AbState.build(emptyList(), -6.0, tone, AbMode.Bypass, true)))
        val off = run(mixer(AbState.build(emptyList(), -6.0, tone, AbMode.Bypass, false)))
        val eq = run(mixer(AbState.build(emptyList(), -6.0, tone, AbMode.Eq, true)))
        for (i in on.indices) assertEquals(eq[i].toDouble(), on[i].toDouble(), 1e-5)
        assertTrue(off.maxOf { abs(it) } > 1.9f * on.maxOf { abs(it) })
    }

    @Test
    fun modeSwitchCrossfadesWithoutAJump() {
        val eq = listOf(EqBand("PK", 1000.0, 6.0, 1.0))
        val m = mixer(AbState.build(eq, 0.0, tone, AbMode.Bypass, false))
        run(m)
        m.state = AbState.build(eq, 0.0, tone, AbMode.Eq, false)
        val out = FloatArray(1024)
        m.render(out, 512)
        var maxStep = 0f
        for (i in 1 until 512) maxStep = maxOf(maxStep, abs(out[2 * i] - out[2 * (i - 1)]))
        assertTrue(maxStep < 0.3f, "step $maxStep")   // a 1 kHz tone at 0.5-1.0 amplitude moves at most ~0.13 per sample
    }

    @Test
    fun coefficientSwapKeepsFilterStateAndIsFinite() {
        val m = mixer(AbState.build(listOf(EqBand("PK", 1000.0, 6.0, 1.0)), 0.0, tone, AbMode.Eq, true))
        run(m, 3)
        m.state = AbState.build(listOf(EqBand("PK", 1200.0, 9.0, 1.5)), 0.0, tone, AbMode.Eq, true)
        assertTrue(run(m, 3).all { it.isFinite() && abs(it) <= CLIP })
    }

    @Test
    fun outputIsClippedAndStartsAndStopsWithARamp() {
        val loud = AbSource("loud", FloatArray(2048) { 5f })
        val m = AbMixer().apply { level = 1.0; state = AbState.build(emptyList(), 0.0, loud, AbMode.Eq, true) }
        val first = FloatArray(1024)
        m.render(first, 512)
        assertEquals(0f, first[0], 0.01f)                          // starts at silence
        assertTrue(first.all { abs(it) <= CLIP })
        val steady = run(m)
        assertEquals(CLIP, steady[0], 0f)                          // clip guard, not a wrap or a blow-up
        m.stopping = true
        assertTrue(!m.silent)
        repeat(6) { m.render(first, 512) }
        assertTrue(m.silent)
        assertEquals(0f, first[1022], 0f)
    }

    @Test
    fun aNewPreampIsRampedInNotJumped() {
        val dc = AbSource("dc", FloatArray(48000 * 2) { 0.5f })
        val m = mixer(AbState.build(emptyList(), 0.0, dc, AbMode.Eq, false))
        run(m)
        m.state = AbState.build(emptyList(), -12.0, dc, AbMode.Eq, false)
        val out = run(m, 1)
        assertEquals(0.5, out[0].toDouble(), 0.01)
        assertEquals(0.5 * 10.0.pow(-12.0 / 20.0), out[1022].toDouble(), 1e-4)
        for (i in 2 until 1024 step 2) assertTrue(abs(out[i] - out[i - 2]) < 0.002f)
    }
}
