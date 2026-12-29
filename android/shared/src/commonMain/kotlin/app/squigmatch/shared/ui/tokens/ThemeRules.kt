package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.Tonal
import kotlin.math.abs
import kotlin.math.min

/** Which base a theme is drawn on: the Dark and Black bases are dark (Black has pure-black surfaces for OLED), Light is light. */
enum class SmMode {
    Dark, Black, Light;

    val isLight: Boolean get() = this == Light
}

/** Flat panels are solid; Glass panels are translucent and blur a coloured backdrop. */
enum class SmMaterial { Flat, Glass }

/**
 * The theme engine's rules, ported from the Reference design 2 prototype (reference-2/match.html and themes.html):
 * the legibility floors, the signal colour (neutral and high-contrast themes, and the light-mode split), and the
 * curve-colour collision fallback. Pure colour maths on "#RRGGBB" strings, so it runs in plain unit tests.
 */
object ThemeRules {
    /** Body and muted text on every surface it can sit on. */
    const val MIN_TEXT_CONTRAST = 4.5

    /** The signal (accent) colour against a panel. */
    const val MIN_SIGNAL_CONTRAST = 3.0

    /** A curve whose hue is within this many degrees of the signal switches to a fallback. */
    const val NEAR_DEGREES = 28.0

    /** The signal for neutral (colourfulness 0) themes is the Windows accent. */
    const val NEUTRAL_DARK = "#60CDFF"
    const val NEUTRAL_LIGHT = "#005FB8"

    /** High contrast: cyan on the dark bases, a strong blue on light. */
    const val HIGH_CONTRAST_DARK = "#6CE7FF"
    const val HIGH_CONTRAST_LIGHT = "#0040C0"
    const val HIGH_CONTRAST_ID = "high-contrast"

    private const val STEEL_DARK = "#8DB4D8"
    private const val STEEL_LIGHT = "#36658C"
    private const val YELLOW_DARK = "#FFD54A"
    private const val YELLOW_LIGHT = "#8A5A00"
    private val ERROR_FALLBACKS_DARK = listOf("#F2C14E", "#FF7AC0", "#5FD4F0")
    private val ERROR_FALLBACKS_LIGHT = listOf("#9A6700", "#B0306A", "#00708A")

    fun contrast(a: String, b: String): Double = Tonal.contrast(a, b)

    /** The text colour for content on [bg]: near-black or white, whichever has more contrast. */
    fun onColour(bg: String): String = if (contrast(bg, "#000000") >= contrast(bg, "#FFFFFF")) "#111111" else "#FFFFFF"

    /** Hue in degrees (0..360), or null for a grey. */
    fun hue(hex: String): Double? {
        val c = Tonal.hexToRgb(hex)
        val (r, g, b) = Triple(c[0], c[1], c[2])
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val d = mx - mn
        if (d == 0.0) return null
        val x = when (mx) {
            r -> ((g - b) / d) % 6
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return (x * 60 + 360) % 360
    }

    /** HSV saturation, 0..1. */
    fun sat(hex: String): Double {
        val c = Tonal.hexToRgb(hex)
        val mx = maxOf(c[0], c[1], c[2])
        val mn = minOf(c[0], c[1], c[2])
        return if (mx > 0) (mx - mn) / mx else 0.0
    }

    /** Hue distance in degrees (0..180), or null when either colour is a grey or nearly one (saturation under 0.15). */
    fun hueDistance(a: String, b: String): Double? {
        val x = hue(a)
        val y = hue(b)
        if (x == null || y == null || sat(a) < 0.15 || sat(b) < 0.15) return null
        val d = abs(x - y)
        return min(d, 360 - d)
    }

    /** True when [a] and [b] are both colourful and within [NEAR_DEGREES] of each other in hue. */
    fun near(a: String, b: String): Boolean = hueDistance(a, b)?.let { it < NEAR_DEGREES } ?: false

    /** The roles [spec] draws in [mode] (the Black base is the dark base with true-black surfaces). */
    fun roles(spec: ThemeSpec, mode: SmMode): Map<String, String> = Tonal.roles(spec, dark = !mode.isLight, trueBlack = mode == SmMode.Black)

    /**
     * The signal colour of [spec] in [mode]: strong cyan or blue for High contrast, the Windows accent for neutral
     * themes (colourfulness 0), else the theme's primary. In light mode this is a deep tone, for text, curves and fills alike.
     */
    fun signal(spec: ThemeSpec, mode: SmMode, roles: Map<String, String> = roles(spec, mode)): String = when {
        spec.id == HIGH_CONTRAST_ID -> if (mode.isLight) HIGH_CONTRAST_LIGHT else HIGH_CONTRAST_DARK
        spec.colourfulness == 0 -> if (mode.isLight) NEUTRAL_LIGHT else NEUTRAL_DARK
        else -> roles.getValue("primary")
    }

    /**
     * Moves [fg] towards [ink] in small steps until it has at least [min] contrast on every one of [bgs] (and returns
     * it unchanged when it already does). Keeps a custom theme legible when its seed gives a weak tone.
     */
    fun legible(fg: String, bgs: List<String>, min: Double, ink: String): String {
        fun ok(c: String) = bgs.all { contrast(c, it) >= min }
        if (ok(fg)) return fg
        var k = 0.05
        while (k < 1.0) {
            val c = Tonal.mix(fg, ink, k)
            if (ok(c)) return c
            k += 0.05
        }
        return ink
    }

    /** The most the EQ curve fades from the signal into the card. */
    private const val EQ_FADE = 0.5

    /**
     * The EQ curve: a duller tone of the [signal], faded towards the card ([panels]' first) as far as it still has 3:1 on
     * every one of [panels]. Where the signal has no contrast to give away, it moves towards [ink] instead.
     */
    fun eqCurve(signal: String, panels: List<String>, ink: String): String {
        var t = EQ_FADE
        while (t >= 0.25) {
            val c = Tonal.mix(signal, panels.first(), t)
            if (panels.all { contrast(c, it) >= MIN_SIGNAL_CONTRAST }) return c
            t -= 0.05
        }
        return legible(Tonal.mix(signal, ink, EQ_FADE), panels, MIN_SIGNAL_CONTRAST, ink)
    }

    /** The two curve colours that must stay distinguishable from the signal. */
    data class DataColours(val error: String, val source: String)

    /**
     * The error and source curve colours: a curve whose hue is within [NEAR_DEGREES] of the [signal] swaps to a
     * fallback. Neutral themes give the source a clear hue (steel); High contrast uses yellow.
     */
    fun dataColours(spec: ThemeSpec, mode: SmMode, roles: Map<String, String>, signal: String): DataColours {
        val light = mode.isLight
        val yellow = if (light) YELLOW_LIGHT else YELLOW_DARK
        val steel = if (light) STEEL_LIGHT else STEEL_DARK
        var err = roles.getValue("error")
        if (near(err, signal)) err = (if (light) ERROR_FALLBACKS_LIGHT else ERROR_FALLBACKS_DARK).firstOrNull { !near(it, signal) } ?: err
        var src = roles.getValue("tertiary")
        if (sat(src) < 0.12) src = steel
        if (spec.id == HIGH_CONTRAST_ID) src = yellow
        if (near(src, signal)) src = if (near(steel, signal)) yellow else steel
        return DataColours(err, src)
    }
}
