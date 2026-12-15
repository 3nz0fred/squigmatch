package app.squigmatch.android.ui.theme

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Colour themes generated from a seed colour. This mirrors squigmatch/ui/themes.py (the PC app) line for line, and
 * both are tested against the golden values in squigmatch/data/themes.json.
 *
 * "HSL tonal palettes" (a documented simplification of Material 3's HCT, so no colour library is needed): a tonal
 * palette has a hue and an HSL saturation, and its colour at tone T (0 black .. 100 white) is the colour of that hue
 * and saturation whose CIE L* equals T, found by bisection on the HSL lightness. A tone is therefore a real
 * perceptual lightness, so tone 40 on tone 100 has about 5.7:1 contrast. The colour roles are fixed tones of the
 * primary, secondary, tertiary, neutral, neutral-variant and error palettes (tables below).
 *
 * Colours here are plain "#RRGGBB" strings; [argb] converts for Compose. No Android or Compose imports, so the
 * generator runs in plain JUnit tests.
 */
object Tonal {
    val CONTRASTS = listOf("standard", "medium", "high")

    // ---- colour maths
    fun hexToRgb(hex: String): DoubleArray {
        val h = hex.removePrefix("#")
        return DoubleArray(3) { h.substring(it * 2, it * 2 + 2).toInt(16) / 255.0 }
    }

    fun rgbToHex(r: Double, g: Double, b: Double): String {
        fun c(v: Double) = Math.rint(v * 255).toInt().coerceIn(0, 255)
        return "#%02X%02X%02X".format(c(r), c(g), c(b))
    }

    fun rgbToHex(rgb: DoubleArray): String = rgbToHex(rgb[0], rgb[1], rgb[2])

    /** [h] in degrees, [s] and [l] in 0..1. */
    fun hslToRgb(h: Double, s: Double, l: Double): DoubleArray {
        val hue = (((h % 360.0) + 360.0) % 360.0) / 360.0
        val q = if (l < 0.5) l * (1 + s) else l + s - l * s
        val p = 2 * l - q
        fun channel(t0: Double): Double {
            val t = ((t0 % 1.0) + 1.0) % 1.0
            return when {
                t < 1.0 / 6 -> p + (q - p) * 6 * t
                t < 1.0 / 2 -> q
                t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                else -> p
            }
        }
        return doubleArrayOf(channel(hue + 1.0 / 3), channel(hue), channel(hue - 1.0 / 3))
    }

    /** (hue degrees, saturation, lightness) of an "#RRGGBB" colour. */
    fun hexToHsl(hex: String): DoubleArray {
        val (r, g, b) = hexToRgb(hex).toList()
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return doubleArrayOf(0.0, 0.0, l)
        val d = mx - mn
        val s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            r -> (g - b) / d + (if (g < b) 6 else 0)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return doubleArrayOf(h * 60.0, s, l)
    }

    private fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun luminance(r: Double, g: Double, b: Double) = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)

    fun luminance(hex: String): Double = hexToRgb(hex).let { luminance(it[0], it[1], it[2]) }

    fun lstar(y: Double): Double = if (y > 216.0 / 24389) 116 * y.pow(1.0 / 3) - 16 else y * 24389 / 27

    /** WCAG contrast ratio of two "#RRGGBB" colours. */
    fun contrast(a: String, b: String): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** The colour of [hue] and HSL saturation [sat] whose CIE L* is [tone]. */
    fun tone(hue: Double, sat: Double, tone: Double): String {
        if (tone <= 0) return "#000000"
        if (tone >= 100) return "#FFFFFF"
        var lo = 0.0
        var hi = 1.0
        repeat(40) {
            val mid = (lo + hi) / 2
            val (r, g, b) = hslToRgb(hue, sat, mid).toList()
            if (lstar(luminance(r, g, b)) < tone) lo = mid else hi = mid
        }
        val (r, g, b) = hslToRgb(hue, sat, (lo + hi) / 2).toList()
        return rgbToHex(r, g, b)
    }

    fun mix(a: String, b: String, amount: Double): String {
        val x = hexToRgb(a)
        val y = hexToRgb(b)
        return rgbToHex(x[0] + (y[0] - x[0]) * amount, x[1] + (y[1] - x[1]) * amount, x[2] + (y[2] - x[2]) * amount)
    }

    // ---- role tables: index = contrast level (standard, medium, high)
    private val LIGHT = mapOf(
        "primary" to intArrayOf(40, 32, 24), "primaryContainer" to intArrayOf(90, 86, 82),
        "onContainer" to intArrayOf(10, 8, 4), "onSurface" to intArrayOf(10, 8, 2),
        "onSurfaceVariant" to intArrayOf(30, 25, 15), "outline" to intArrayOf(50, 42, 30),
    )
    private val DARK = mapOf(
        "primary" to intArrayOf(80, 85, 92), "primaryContainer" to intArrayOf(30, 26, 22),
        "onContainer" to intArrayOf(90, 94, 98), "onSurface" to intArrayOf(90, 94, 98),
        "onSurfaceVariant" to intArrayOf(80, 85, 92), "outline" to intArrayOf(60, 70, 80),
    )

    /** Surface tones: surface, lowest, low, container, high, highest, dim, bright. */
    private fun surfaceTones(colourful: Boolean, dark: Boolean): IntArray = when {
        !dark && !colourful -> intArrayOf(98, 100, 96, 94, 92, 90, 87, 98)
        !dark -> intArrayOf(95, 98, 92, 89, 85, 81, 80, 96)
        !colourful -> intArrayOf(6, 4, 10, 12, 17, 22, 6, 24)
        else -> intArrayOf(12, 8, 16, 20, 26, 32, 10, 34)
    }
    private val BLACK = intArrayOf(0, 0, 4, 8, 12, 16, 0, 20)

    private class Pal(val hue: Double, val sat: Double) {
        fun at(t: Int) = tone(hue, sat, t.toDouble())
    }

    private fun palettes(spec: ThemeSpec): Map<String, Pal> {
        val h = hexToHsl(spec.seed)
        val hue = h[0]
        val s = h[1]
        if (spec.variant == "mono") {
            val z = Pal(hue, 0.0)
            return mapOf("p" to z, "s" to z, "t" to z, "n" to z, "nv" to z, "e" to Pal(4.0, 0.0))
        }
        val colourful = spec.variant == "colourful"
        fun clampSat(v: Double) = if (colourful) min(1.0, max(0.6, v)) else min(0.9, max(0.25, v))
        val pSat = clampSat(s)
        val out = mutableMapOf(
            "p" to Pal(hue, pSat),
            "s" to Pal(hue + (if (colourful) 40 else 0), pSat * (if (colourful) 0.8 else 0.4)),
            "t" to Pal(hue + (if (colourful) -80 else 60), pSat * (if (colourful) 1.0 else 0.7)),
            "n" to Pal(hue, if (colourful) 0.55 else 0.06),
            "nv" to Pal(hue, if (colourful) 0.50 else 0.10),
            "e" to Pal(4.0, 0.8),
        )
        spec.secondary?.let { c -> hexToHsl(c).let { out["s"] = Pal(it[0], clampSat(it[1])) } }
        spec.tertiary?.let { c -> hexToHsl(c).let { out["t"] = Pal(it[0], clampSat(it[1])) } }
        return out
    }

    /** All colour roles ("#RRGGBB") of [spec], drawn light or [dark]. [trueBlack] defaults to the spec's own. */
    fun roles(spec: ThemeSpec, dark: Boolean, trueBlack: Boolean = spec.trueBlack): Map<String, String> {
        val pal = palettes(spec)
        val c = CONTRASTS.indexOf(spec.contrast).coerceAtLeast(0)
        val black = trueBlack && dark
        val t = if (dark) DARK else LIGHT
        val surf = if (black) BLACK else surfaceTones(spec.variant == "colourful", dark)
        val r = linkedMapOf<String, String>()
        fun accent(name: String, key: String) {
            val p = pal.getValue(key)
            val cap = name.replaceFirstChar { it.uppercase() }
            r[name] = p.at(t.getValue("primary")[c])
            r["on$cap"] = p.at(if (dark) 20 else 100)
            r[name + "Container"] = p.at(t.getValue("primaryContainer")[c])
            r["on${cap}Container"] = p.at(t.getValue("onContainer")[c])
        }
        accent("primary", "p"); accent("secondary", "s"); accent("tertiary", "t"); accent("error", "e")
        val n = pal.getValue("n")
        val nv = pal.getValue("nv")
        r["background"] = n.at(surf[0]); r["surface"] = r.getValue("background")
        r["onBackground"] = n.at(t.getValue("onSurface")[c]); r["onSurface"] = r.getValue("onBackground")
        r["surfaceVariant"] = nv.at(if (dark) 30 else 90)
        r["onSurfaceVariant"] = nv.at(t.getValue("onSurfaceVariant")[c])
        r["outline"] = nv.at(t.getValue("outline")[c])
        r["outlineVariant"] = nv.at(if (dark) 30 else 80)
        r["surfaceDim"] = n.at(surf[6]); r["surfaceBright"] = n.at(surf[7])
        r["surfaceContainerLowest"] = n.at(surf[1]); r["surfaceContainerLow"] = n.at(surf[2])
        r["surfaceContainer"] = n.at(surf[3]); r["surfaceContainerHigh"] = n.at(surf[4])
        r["surfaceContainerHighest"] = n.at(surf[5])
        r["inverseSurface"] = n.at(if (dark) 90 else 20)
        r["inverseOnSurface"] = n.at(if (dark) 20 else 95)
        r["inversePrimary"] = pal.getValue("p").at(if (dark) 40 else 80)
        r["surfaceTint"] = r.getValue("primary")
        r["scrim"] = "#000000"
        return r
    }
}

/** "#RRGGBB" to an opaque ARGB int. */
fun argb(hex: String): Int = 0xFF000000.toInt() or hex.removePrefix("#").toInt(16)
