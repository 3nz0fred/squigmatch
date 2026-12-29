package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.Tonal
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.sqrt

/**
 * Thin lines (curves, sparklines, slot and selection outlines) are drawn with [SmPalette.acText], and the EQ curve with
 * [SmPalette.eqCurve]: both show at 3:1 on a card and its rows, and the EQ tone can be told from Source + EQ.
 */
class LineToneTest {
    private val specs = ThemeSpecs.presets(readBundledText("themes.json")) + ThemeSpec(name = "Amber", seed = "#E8A317", id = "amber", level = 1)

    private fun distance(a: String, b: String): Double {
        val x = Tonal.hexToRgb(a)
        val y = Tonal.hexToRgb(b)
        val scale = if (maxOf(x.max(), y.max()) <= 1.0) 255.0 else 1.0
        return sqrt((0..2).sumOf { (x[it] - y[it]) * (x[it] - y[it]) }) * scale
    }

    @Test fun linesAreLegibleOnCardsInEveryThemeAndMode() {
        val bad = mutableListOf<String>()
        for (spec in specs) for (mode in SmMode.entries) for (material in SmMaterial.entries) {
            val p = SmPalette.build(spec, mode, material)
            for ((name, line) in listOf("line" to p.acText, "eq" to p.eqCurve)) for ((panel, bg) in listOf("s1" to p.s1, "s2" to p.s2)) {
                val r = ThemeRules.contrast(line, bg)
                if (r < ThemeRules.MIN_SIGNAL_CONTRAST) bad += "${spec.id}/$mode $name on $panel %.2f".format(r)
            }
        }
        assertTrue(bad.isEmpty(), bad.toString())
    }

    @Test fun theEqCurveIsNotTheColourOfSourcePlusEq() {
        val bad = mutableListOf<String>()
        for (spec in specs) for (mode in SmMode.entries) {
            val p = SmPalette.build(spec, mode)
            val d = distance(p.acText, p.eqCurve)
            if (d < 40) bad += "${spec.id}/$mode %s vs %s = %.0f".format(p.acText, p.eqCurve, d)
        }
        assertTrue(bad.isEmpty(), bad.toString())
    }
}
