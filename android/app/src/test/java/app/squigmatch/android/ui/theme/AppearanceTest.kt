package app.squigmatch.android.ui.theme

import androidx.compose.ui.graphics.toArgb
import app.squigmatch.android.ui.AppSettings
import app.squigmatch.android.ui.Dark
import app.squigmatch.android.ui.schemeFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private val SHARED_THEMES = File("../../squigmatch/data/themes.json")
private val SHARED_STYLES = File("../../squigmatch/data/styles.json")
private val PYTHON_STYLE = File("../../squigmatch/ui/style.py")

class AppearanceTest {
    @Test fun galleryOrderMatchesThemesJson() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        assertEquals(
            listOf("Graphite", "High contrast", "Slate", "Ocean", "Forest", "Sunset", "Colourful"),
            presets.map { it.name },
        )
        assertEquals(
            listOf("mono", "high-contrast", "default", "ocean", "forest", "sunset", "colourful"),
            presets.map { it.id },
        )
        val custom = listOf(ThemeSpec("Alpha", "#2D6FD2"), ThemeSpec("Beta", "#E03E52", variant = "colourful"))
        val gallery = ThemeState(presets, custom).gallery
        assertEquals(presets + custom, gallery)
        assertEquals(
            listOf("Graphite", "High contrast", "Slate", "Ocean", "Forest", "Sunset", "Colourful", "Alpha", "Beta"),
            gallery.map { it.name },
        )
    }

    @Test fun colourfulnessDotsAreOneToFour() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        assertEquals(listOf(1, 1, 2, 2, 3, 4, 4), presets.map { it.dots })
        for (p in presets) {
            assertEquals(p.colourfulness + 1, p.dots, p.id)
            assertTrue(p.dots in 1..4, p.id)
        }
        assertEquals(2, ThemeSpec("Plain", "#0B79C4").dots)
        assertEquals(4, ThemeSpec("Rich", "#0B79C4", variant = "colourful").dots)
        for (level in 0..3) {
            val spec = ThemeSpec("L$level", "#0B79C4", level = level)
            assertEquals(level + 1, spec.dots)
            assertTrue(spec.dots in 1..4)
        }
    }

    @Test fun currentStyleMapsToFlatLabelWhileSavedKeyStaysCurrent() {
        assertEquals("Flat", StyleSpecs.styleLabel(StyleSpecs.CURRENT))
        assertEquals("Flat", StyleSpecs.styleLabel("current"))
        assertEquals("Glass", StyleSpecs.styleLabel(StyleSpecs.GLASS))
        assertEquals("Flat", StyleSpecs.styleLabel("unknown"))
        assertEquals("current", AppSettings.cleanStyle("current"))
        assertEquals("current", AppSettings().style)
    }

    @Test fun depthConstantsMatchWindowsValues() {
        assertTrue(DepthDefaults.FLAT_CARD_ELEVATION.value in 1f..2f)
        assertEquals(0.22f, DepthDefaults.SHEEN_ALPHA_DARK)
        assertEquals(0.18f, DepthDefaults.SHEEN_ALPHA_LIGHT)
        assertEquals(0.55f, DepthDefaults.SHEEN_STOP)
        assertEquals(0.45f, DepthDefaults.INPUT_TOP_EDGE_ALPHA_DARK)
        assertEquals(0.10f, DepthDefaults.INPUT_TOP_EDGE_ALPHA_LIGHT)
        assertEquals(0.45f, DepthDefaults.inputTopEdgeAlpha(dark = true))
        assertEquals(0.10f, DepthDefaults.inputTopEdgeAlpha(dark = false))
        if (PYTHON_STYLE.exists()) {
            val src = PYTHON_STYLE.readText()
            assertTrue("\"sheen\": {\"dark\": 0.22, \"light\": 0.18}, \"sheen_stop\": 0.55" in src)
            assertTrue("\"input_top\": {\"dark\": 0.45, \"light\": 0.10}" in src)
        }
    }

    @Test fun sheenAlphaPreservesButtonContrast() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        for (spec in listOf<ThemeSpec?>(null) + presets) {
            for ((dark, black) in listOf(false to false, true to false, true to true)) {
                val scheme = schemeFor(spec, dark, black)
                val accent = scheme.primary.toArgb()
                val onAccent = scheme.onPrimary.toArgb()
                val alpha = DepthDefaults.sheenAlpha(accent, onAccent, dark)
                assertTrue(alpha in 0f..(if (dark) 0.22f else 0.18f))
                val topBg = composite(0xFFFFFFFF.toInt(), alpha.toDouble(), accent)
                val ratio = contrastRatio(topBg, onAccent)
                assertTrue(ratio >= GLASS_MIN_CONTRAST, "${spec?.id} dark=$dark black=$black alpha=$alpha ratio=$ratio")
            }
        }
        val slateDark = schemeFor(null, dark = true, trueBlack = false)
        assertEquals(0.22f, DepthDefaults.sheenAlpha(slateDark.primary.toArgb(), slateDark.onPrimary.toArgb(), dark = true))
        val slateLight = schemeFor(null, dark = false, trueBlack = false)
        assertEquals(0.15f, DepthDefaults.sheenAlpha(slateLight.primary.toArgb(), slateLight.onPrimary.toArgb(), dark = false))
    }

    @Test fun galleryPresetsAreReadableInAllSixCombinations() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        val glass = StyleSpecs.parse(SHARED_STYLES.readText())!!
        for (spec in listOf<ThemeSpec?>(null) + presets) {
            for (isGlass in listOf(false, true)) {
                for ((dark, black) in listOf(false to false, true to false, true to true)) {
                    val scheme = schemeFor(spec, dark, black)
                    val level = spec?.colourfulness ?: 1
                    val failures = themeUnreadable(scheme, isGlass, dark, glass, level)
                    assertEquals(emptyList<String>(), failures, "${spec?.id} glass=$isGlass dark=$dark black=$black")
                    assertTrue(
                        isThemeReadable(spec, isGlass, dark, black, glass),
                        "${spec?.id} glass=$isGlass dark=$dark black=$black",
                    )
                }
            }
        }
        val broken = Dark.copy(onSurface = Dark.background)
        assertTrue("onSurface on surface" in themeUnreadable(broken, isGlass = false, dark = true, glass = glass))
    }
}
