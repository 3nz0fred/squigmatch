package app.squigmatch.android.ui.theme

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The Glass contrast maths: a line-for-line port of the PC app's squigmatch/ui/glass_spec.py (and the luminance of
 * squigmatch/ui/themes.py, sRGB threshold 0.04045). Colours are 0xAARRGGBB Ints (the alpha byte is ignored); alphas are
 * Doubles so every step reproduces Python's floats. tests/data/glass_vectors.json pins the numbers for both apps.
 */
const val GLASS_MAX_ALPHA = 0.85
const val GLASS_MIN_CONTRAST = 4.5

private fun chan(c: Int, shift: Int): Double = ((c shr shift) and 0xFF) / 255.0

private fun linear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

fun luminance(c: Int): Double =
    0.2126 * linear(chan(c, 16)) + 0.7152 * linear(chan(c, 8)) + 0.0722 * linear(chan(c, 0))

fun contrastRatio(fg: Int, bg: Int): Double {
    val la = luminance(fg)
    val lb = luminance(bg)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/** Python's round(x, 2): the exact binary value, half to even (not x * 100, which rounds a second time). */
internal fun round2(x: Double): Double = BigDecimal(x).setScale(2, RoundingMode.HALF_EVEN).toDouble()

/** `top` at `alpha` over opaque `under`; each channel rounds half to even, as Python's round() does. */
fun composite(top: Int, alpha: Double, under: Int): Int {
    var out = 0xFF
    for (shift in intArrayOf(16, 8, 0)) {
        val v = Math.rint((chan(top, shift) * alpha + chan(under, shift) * (1 - alpha)) * 255).toInt()
        out = (out shl 8) or v
    }
    return out
}

fun backdropPeakAlpha(
    texts: List<Int>, blobs: List<Int>, bg: Int, start: Double = 0.55, floor: Double = 0.10,
): Double {
    val kept = texts.filter { contrastRatio(it, bg) >= GLASS_MIN_CONTRAST }
    var a = start
    while (a > floor + 1e-9) {
        if (kept.all { t -> blobs.all { b -> contrastRatio(t, composite(b, a, bg)) >= GLASS_MIN_CONTRAST } }) return a
        a = round2(a - 0.05)
    }
    return floor
}

private fun hexOf(c: Int): String = "#%06X".format(c and 0xFFFFFF)

private fun intOf(hex: String): Int = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()

/** `mix(a, b, amount)` of the PC app's themes.py: [a] moved [amount] of the way to [b], per channel. */
fun mixColours(a: Int, b: Int, amount: Double): Int = intOf(Tonal.mix(hexOf(a), hexOf(b), amount))

/**
 * themes.text_safe: [colour] itself when it reads [ratio]:1 on [fill]; otherwise [colour] mixed toward [text] in 0.05
 * steps until it does (the PC app draws captions, links, warnings and errors in these).
 */
fun textSafe(colour: Int, text: Int, fill: Int, ratio: Double = GLASS_MIN_CONTRAST): Int {
    var amount = 0.0
    while (amount < 1.0 && contrastRatio(mixColours(colour, text, amount), fill) < ratio) amount = round2(amount + 0.05)
    return if (amount != 0.0) mixColours(colour, text, amount) else colour
}

fun safePanelAlpha(text: Int, panel: Int, backdrops: List<Int>, start: Double): Double {
    var a = start
    while (a < GLASS_MAX_ALPHA - 1e-9) {
        if (backdrops.all { b -> contrastRatio(text, composite(panel, a, b)) >= GLASS_MIN_CONTRAST }) return a
        a = round2(a + 0.05)
    }
    return GLASS_MAX_ALPHA
}

fun stripAlpha(texts: List<Int>, panel: Int, backdrops: List<Int>, bg: Int, start: Double): Double {
    val kept = texts.filter { contrastRatio(it, bg) >= GLASS_MIN_CONTRAST }
    return (kept.map { safePanelAlpha(it, panel, backdrops, start) } + start).max()
}

fun statusPillAlpha(texts: List<Int>, bg: Int, backdrops: List<Int>, start: Double): Double {
    val need = texts.map { it to min(GLASS_MIN_CONTRAST, contrastRatio(it, bg)) }
    var a = start
    while (a < 1.0 - 1e-9) {
        if (need.all { (t, n) -> backdrops.all { b -> contrastRatio(t, composite(bg, a, b)) >= n } }) return a
        a = round2(a + 0.05)
    }
    return 1.0
}
