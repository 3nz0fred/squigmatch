package app.squigmatch.android.audio

import app.squigmatch.android.eq.EqBand
import kotlin.math.max
import kotlin.math.pow

// Pure Kotlin (no Android imports): the audio-thread half of the A/B player, ported from
// squigmatch/audio.py AudioEngine.render / _mix, plus a master level ramp and a clip guard.

/** What is played: audio.AUDIO_MODES = bypass, eq, delta. */
enum class AbMode(val label: String) { Bypass("Bypass"), Eq("EQ"), Difference("Difference") }

/** An interleaved stereo float buffer at [AB_FS], looped. [name] only labels it. */
class AbSource(val name: String, val frames: FloatArray) {
    /** The signal's power per analysis-grid band, for the loudness match (cached; computed off the audio thread). */
    val bandPower: DoubleArray by lazy {
        val n = frames.size / 2
        AbDsp.signalBandPower(listOf(FloatArray(n) { frames[2 * it] }, FloatArray(n) { frames[2 * it + 1] }))
    }
}

/**
 * One immutable snapshot of everything the audio thread needs (audio.py's `_state` tuple). The UI side builds a
 * new one and assigns it with one write; the audio thread reads it once per block.
 * [eqGain] is the preamp; [loudGain] is the K-weighted loudness of the EQ path relative to the raw signal
 * (including the preamp), applied to Bypass when [loudnessMatch] is on.
 */
class AbState(
    val sos: DoubleArray,
    val eqGain: Double,
    val loudGain: Double,
    val source: AbSource,
    val mode: AbMode,
    val loudnessMatch: Boolean,
) {
    val sections: Int get() = sos.size / 6

    companion object {
        /** audio.AudioEngine._publish: filters, preamp (dB) and settings to a state. Slow (loudness): not for the audio thread. */
        fun build(bands: List<EqBand>, preampDb: Double, source: AbSource, mode: AbMode, loudnessMatch: Boolean): AbState {
            val eqDb = AbDsp.cascadeDb(bands)
            val loudDb = AbDsp.loudnessGainDb(eqDb, source.bandPower) + preampDb
            return AbState(
                AbDsp.toSos(bands), 10.0.pow(preampDb / 20.0), 10.0.pow(loudDb / 20.0),
                source, mode, loudnessMatch,
            )
        }
    }
}

/** Crossfade length for A/B, source and filter-structure changes (audio.FADE_SECONDS). */
const val FADE_SECONDS = 0.025

/** Clip guard ceiling (audio.render clips to +-0.99). */
const val CLIP = 0.99f

class AbMixer(private val fs: Int = AB_FS) {

    @Volatile var state: AbState? = null
    /** Master gain (linear), set by the level slider. */
    @Volatile var level: Double = 0.5
    /** Set to fade out; [silent] turns true once the ramp reaches zero. */
    @Volatile var stopping: Boolean = false
    @Volatile var silent: Boolean = false
        private set

    // ---- audio-thread-owned
    private class Voice(var sos: DoubleArray, var zi: DoubleArray, var source: AbSource, var pos: Int)
    private var voice: Voice? = null
    private var cbSource: AbSource? = null
    private var cbSections = -1
    private var cbCfg: Cfg? = null
    private var cbKey: Pair<AbMode, Boolean>? = null
    private var fadeLeft = 0
    private var fadeOld: Voice? = null
    private var fadeCfg: Cfg? = null
    private val fadeLen = max(1, (FADE_SECONDS * fs).toInt())
    private var master = 0.0                      // current master gain; ramps to its target
    private val rampStep = 1.0 / (0.04 * fs)      // 40 ms from silence to full, either way
    private var tmpX = FloatArray(0)
    private var tmpY = FloatArray(0)
    private var tmpO = FloatArray(0)
    private var tmpOy = FloatArray(0)

    private class Cfg(val mode: AbMode, val eqGain: Double, val bypassGain: Double)

    /** Fills [out] (interleaved stereo, [frames] frames) with the next block. Silence while there is no state. */
    fun render(out: FloatArray, frames: Int) {
        val st = state
        if (st == null) { out.fill(0f, 0, frames * 2); if (stopping) silent = true; return }
        val cfg = Cfg(st.mode, st.eqGain, if (st.loudnessMatch) st.loudGain else 1.0)
        val key = st.mode to st.loudnessMatch
        if (tmpX.size < frames * 2) {
            tmpX = FloatArray(frames * 2); tmpY = FloatArray(frames * 2)
            tmpO = FloatArray(frames * 2); tmpOy = FloatArray(frames * 2)
        }

        var v = voice
        if (v == null || cbSource == null) {                       // fresh start: nothing to fade from
            v = Voice(st.sos, DoubleArray(st.sections * 4), st.source, 0)
            voice = v; fadeLeft = 0; fadeOld = null
        } else if (st.source !== cbSource || st.sections != cbSections) {
            // new source or filter structure: the old voice plays out while the new one fades in
            fadeOld = Voice(v.sos, v.zi, v.source, v.pos)
            fadeCfg = cbCfg; fadeLeft = fadeLen
            val keepPos = if (st.source === cbSource) v.pos else 0
            v = Voice(st.sos, DoubleArray(st.sections * 4), st.source, keepPos)
            voice = v
        } else if (key != cbKey) {                                  // A/B or mode change: fade between the two outputs
            fadeOld = null; fadeCfg = cbCfg; fadeLeft = fadeLen
        }
        v.sos = st.sos                                             // same structure: new coefficients, state kept

        readAndFilter(v, frames, tmpX, tmpY)
        mix(tmpX, tmpY, cfg, frames, out)

        if (fadeLeft > 0) {
            val n = minOf(frames, fadeLeft)
            val old = fadeOld
            val prev = fadeCfg!!
            if (old != null) {
                readAndFilter(old, n, tmpO, tmpOy)
                mix(tmpO, tmpOy, prev, n, tmpO)
            } else {
                mix(tmpX, tmpY, prev, n, tmpO)
            }
            for (i in 0 until n) {
                val w = ((fadeLen - fadeLeft + 1 + i).toDouble() / fadeLen).toFloat()
                out[2 * i] = tmpO[2 * i] * (1f - w) + out[2 * i] * w
                out[2 * i + 1] = tmpO[2 * i + 1] * (1f - w) + out[2 * i + 1] * w
            }
            fadeLeft -= n
            if (fadeLeft == 0) fadeOld = null
        }
        cbSource = st.source; cbSections = st.sections; cbCfg = cfg; cbKey = key

        // master level with a start/stop ramp, then the clip guard (and NaN guard)
        val target = if (stopping) 0.0 else level
        for (i in 0 until frames) {
            master = if (master < target) minOf(target, master + rampStep) else max(target, master - rampStep)
            val g = master.toFloat()
            for (c in 0..1) {
                var s = out[2 * i + c] * g
                if (s != s) s = 0f
                out[2 * i + c] = if (s > CLIP) CLIP else if (s < -CLIP) -CLIP else s
            }
        }
        if (stopping && master <= 0.0) silent = true
    }

    /** Reads [frames] frames from the voice's looped source into [x] and runs the biquad cascade into [y]. */
    private fun readAndFilter(v: Voice, frames: Int, x: FloatArray, y: FloatArray) {
        val buf = v.source.frames
        val total = buf.size / 2
        var pos = v.pos
        val sos = v.sos
        val zi = v.zi
        val sections = sos.size / 6
        for (i in 0 until frames) {
            for (c in 0..1) {
                val xin = buf[2 * pos + c].toDouble()
                x[2 * i + c] = xin.toFloat()
                var s = xin
                for (k in 0 until sections) {             // transposed direct form II, as scipy.signal.sosfilt
                    val o = k * 6
                    val zo = (k * 2 + c) * 2
                    val out = sos[o] * s + zi[zo]
                    zi[zo] = sos[o + 1] * s - sos[o + 4] * out + zi[zo + 1]
                    zi[zo + 1] = sos[o + 2] * s - sos[o + 5] * out
                    s = out
                }
                y[2 * i + c] = s.toFloat()
            }
            pos++
            if (pos >= total) pos = 0
        }
        v.pos = pos
    }

    /** audio.AudioEngine._mix. [x] is the source, [y] the EQ'd source; [dst] may be [x]. */
    private fun mix(x: FloatArray, y: FloatArray, cfg: Cfg, frames: Int, dst: FloatArray) {
        val eq = cfg.eqGain.toFloat()
        val byp = cfg.bypassGain.toFloat()
        for (i in 0 until frames * 2) {
            dst[i] = when (cfg.mode) {
                AbMode.Eq -> y[i] * eq
                // (y - x) is what the EQ adds or removes including its phase shift, so it is not silent where the
                // magnitude is flat. Scaled by the preamp only, like the Windows engine.
                AbMode.Difference -> (y[i] - x[i]) * eq
                AbMode.Bypass -> x[i] * byp
            }
        }
    }
}
