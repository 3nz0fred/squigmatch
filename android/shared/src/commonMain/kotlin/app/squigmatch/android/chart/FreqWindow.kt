package app.squigmatch.android.chart

import kotlin.math.log10
import kotlin.math.pow

/** Largest zoom: at most 1/8 of the log axis is visible. */
const val MAX_ZOOM = 8f

private val LOG_LO = log10(FREQ_MIN)
private val LOG_HI = log10(FREQ_MAX)
private val FULL_SPAN = LOG_HI - LOG_LO
private const val SPAN_EPSILON = 1e-4f

/**
 * The visible part of the frequency axis, from [lo] to [hi] Hz on a log scale. [FULL] shows 20 Hz to 20 kHz.
 * Zooming narrows the window (up to [MAX_ZOOM] times) and panning slides it; it never goes past either end
 * of the axis.
 */
data class FreqWindow(val lo: Float = FREQ_MIN, val hi: Float = FREQ_MAX) {
    /** Magnification: 1 for the whole axis, 2 when half of it (on the log scale) is visible, and so on. */
    val zoom: Float get() = FULL_SPAN / (log10(hi) - log10(lo))

    /** Position of [freq] across the window: 0 at [lo], 1 at [hi] (not clamped). */
    fun fraction(freq: Float): Float = (log10(freq) - log10(lo)) / (log10(hi) - log10(lo))

    /** The frequency at [fraction] across the window (0 is [lo], 1 is [hi]). */
    fun freqAt(fraction: Float): Float = 10f.pow(log10(lo) + fraction * (log10(hi) - log10(lo)))

    /**
     * This window zoomed by [factor] (above 1 zooms in) about [anchor] (0..1 across the window, the point that
     * stays put), then panned by [pan] (a fraction of the window's width, positive when the content moves right).
     */
    fun transformed(factor: Float, anchor: Float, pan: Float = 0f): FreqWindow {
        val a = anchor.coerceIn(0f, 1f)
        val span = log10(hi) - log10(lo)
        val newSpan = (span / factor).coerceIn(FULL_SPAN / MAX_ZOOM, FULL_SPAN)
        if (newSpan >= FULL_SPAN - SPAN_EPSILON) return FULL
        val anchorLog = log10(lo) + a * span
        val start = (anchorLog - a * newSpan - pan * newSpan).coerceIn(LOG_LO, LOG_HI - newSpan)
        return FreqWindow(10f.pow(start), 10f.pow(start + newSpan))
    }

    /** The window as the (lo, hi) pair that [ResponseChart] takes. */
    fun toPair(): Pair<Float, Float> = lo to hi

    companion object {
        /** The whole axis, 20 Hz to 20 kHz. */
        val FULL = FreqWindow()
    }
}
