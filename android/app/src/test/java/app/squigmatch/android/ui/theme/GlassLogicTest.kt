package app.squigmatch.android.ui.theme

import androidx.compose.ui.graphics.toArgb
import app.squigmatch.android.ui.AppSettings
import app.squigmatch.android.ui.schemeFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private val SHARED_THEMES = File("../../squigmatch/data/themes.json")
private val SHARED_STYLES = File("../../squigmatch/data/styles.json")

class GlassLogicTest {
    @Test fun styleSettingRoundTrips() {
        assertEquals("glass", AppSettings.cleanStyle("glass"))
        assertEquals("current", AppSettings.cleanStyle("current"))
        assertEquals("current", AppSettings.cleanStyle("neon"))
        assertEquals("current", AppSettings.cleanStyle(null))
        assertEquals("current", AppSettings().style)
    }

    @Test fun glassNeedsValues() {
        assertFalse(StyleState("glass", null).isGlass)
        assertFalse(StyleState("current", null).isGlass)
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        assertTrue(StyleState("glass", v).isGlass)
        assertFalse(StyleState("current", v).isGlass)
    }

    @Test fun blurOnlyFrom31() {
        assertFalse(useLiveBlur(30))
        assertTrue(useLiveBlur(31))
    }

    private fun check(label: String, spec: ThemeSpec?, dark: Boolean, black: Boolean, v: GlassValues) {
        val scheme = schemeFor(spec, dark, black)
        val alpha = glassPanelAlpha(scheme, dark, v)
        val text = scheme.onSurface.toArgb()
        val panel = scheme.surfaceContainerLow.toArgb()
        val bg = scheme.background.toArgb()
        val peak = glassBackdropPeak(scheme, v)
        val backs = glassBackdrops(scheme, v, peak)
        assertTrue(backs.isNotEmpty())
        if (alpha == GLASS_MAX_ALPHA) return
        for (c in backs) {
            val r = contrastRatio(text, composite(panel, alpha, c))
            assertTrue(r >= GLASS_MIN_CONTRAST, "$label dark=$dark black=$black alpha=$alpha over ${c.toString(16)}: $r (bg ${bg.toString(16)})")
        }
    }

    @Test fun everyPresetIsReadableInGlass() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        assertTrue(presets.isNotEmpty())
        val specs = presets + ThemeSpec("light seed", "#FAFAFA") + ThemeSpec("dark seed", "#050505") + null
        for (s in specs) {
            check(s?.name ?: "default", s, dark = false, black = false, v = v)
            check(s?.name ?: "default", s, dark = true, black = false, v = v)
            check(s?.name ?: "default", s, dark = true, black = true, v = v)
        }
    }

    @Test fun alphaStartsAtTheFileValue() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        assertNotNull(v)
        val s = schemeFor(null, dark = true, trueBlack = false)
        assertTrue(glassPanelAlpha(s, true, v) >= v.panelAlphaDark)
        val l = schemeFor(null, dark = false, trueBlack = false)
        assertTrue(glassPanelAlpha(l, false, v) >= v.panelAlphaLight)
    }

    @Test fun shadowOnlyWhereTheBlurIsLive() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        assertEquals(0f, shadowFor(false, v).value)
        assertEquals((v.shadowBlurPx / 3).toFloat(), shadowFor(true, v).value)
    }
}
