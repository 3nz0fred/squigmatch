package app.squigmatch.android.ui.theme

import app.squigmatch.shared.ui.theme.GLASS_MAX_ALPHA
import app.squigmatch.shared.ui.theme.GLASS_MIN_CONTRAST
import app.squigmatch.shared.ui.theme.GlassValues
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.composite
import app.squigmatch.shared.ui.theme.contrastRatio
import app.squigmatch.shared.ui.theme.statusPillAlpha

import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.ui.theme.schemeFor
import app.squigmatch.shared.ui.theme.glassPanelAlpha
import app.squigmatch.shared.ui.theme.glassPanelTexts
import app.squigmatch.shared.ui.theme.glassStripAlpha
import app.squigmatch.shared.ui.theme.glassStatusPillAlpha
import app.squigmatch.shared.ui.theme.glassBackdropPeak
import app.squigmatch.shared.ui.theme.glassBackdrops
import app.squigmatch.shared.ui.theme.glassSafeTextColor
import app.squigmatch.shared.settings.styleChoiceEnabled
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

    @Test fun setStyleSavesAndIgnoresUnknown() {
        // MainViewModel.setStyle is repo.update { it.withStyle(name) }; the view model needs an Application.
        val s = AppSettings()
        assertEquals("glass", s.withStyle("glass").style)
        assertEquals("current", s.withStyle("glass").withStyle("current").style)
        assertEquals("current", s.withStyle("neon").style)
        assertEquals("current", s.withStyle("glass").withStyle("neon").style)
    }

    @Test fun glassIsOfferedOnlyWithItsValues() {
        assertFalse(styleChoiceEnabled(null))
        assertTrue(styleChoiceEnabled(StyleSpecs.parse(SHARED_STYLES.readText())))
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
        val level = spec?.colourfulness ?: 1
        val alpha = glassPanelAlpha(scheme, dark, v, level)
        val texts = glassPanelTexts(scheme, dark)
        val panel = scheme.surfaceContainerLow.toArgb()
        val bg = scheme.background.toArgb()
        val peak = glassBackdropPeak(scheme, v, level)
        val backs = glassBackdrops(scheme, v, peak)
        assertTrue(backs.isNotEmpty())
        if (alpha == GLASS_MAX_ALPHA) return
        for (text in texts.filter { contrastRatio(it, bg) >= GLASS_MIN_CONTRAST }) for (c in backs) {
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

    @Test fun currentKeepsOldContainers() {
        val c = androidx.compose.ui.graphics.Color(0xFF123456)
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        assertEquals(c, containerFor(StyleState("current", null), c))
        assertEquals(c, containerFor(StyleState("current", v), c))
        assertEquals(androidx.compose.ui.graphics.Color.Transparent, containerFor(StyleState("glass", v), c))
        // glass without its values is Current
        assertEquals(c, containerFor(StyleState("glass", null), c))
    }

    @Test fun tintIsTheNormalColourInCurrentAndTheSafeAlphaInGlass() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val scheme = schemeFor(null, dark = true, trueBlack = false)
        val normal = scheme.surfaceContainerLow
        assertEquals(normal, tintFor(StyleState("current", null), normal, scheme))
        assertEquals(normal, tintFor(StyleState("current", v, dark = true), normal, scheme))
        val glass = tintFor(StyleState("glass", v, dark = true), normal, scheme)
        assertEquals(glassPanelAlpha(scheme, true, v).toFloat(), glass.alpha, 1f / 255f)
        assertEquals(normal.copy(alpha = 1f), glass.copy(alpha = 1f))
    }

    @Test fun windowTintIsSolidInGlassAndUntouchedInCurrent() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val scheme = schemeFor(null, dark = true, trueBlack = false)
        val normal = scheme.surfaceContainerHigh
        assertEquals(normal, windowTintFor(StyleState("current", null), normal, scheme))
        assertEquals(normal, windowTintFor(StyleState("current", v), normal, scheme))
        assertEquals(1f, windowTintFor(StyleState("glass", v, dark = true), normal, scheme).alpha)
        // glass without its values is Current
        assertEquals(normal, windowTintFor(StyleState("glass", null), normal, scheme))
    }

    @Test fun stripIsAtLeastAsOpaqueAsItsFloor() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        for (dark in listOf(true, false)) {
            val scheme = schemeFor(null, dark, trueBlack = false)
            val start = if (dark) v.panelAlphaDark else v.panelAlphaLight
            assertTrue(glassStripAlpha(scheme, dark, v) >= start)
            assertTrue(glassStripAlpha(scheme, dark, v) <= 1.0)

        }
    }

    @Test fun statusPillAlphaIsTheSharedMaths() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val scheme = schemeFor(null, dark = true, trueBlack = false)
        val expect = statusPillAlpha(
            listOf(scheme.error, scheme.tertiary).map { it.toArgb() }, scheme.background.toArgb(),
            glassBackdrops(scheme, v, glassBackdropPeak(scheme, v)), v.panelAlphaDark,
        )
        assertEquals(expect, glassStatusPillAlpha(scheme, true, v))
        assertTrue(glassStatusPillAlpha(scheme, true, v) <= 1.0)
    }

    @Test fun barsAreSolidOnlyInGlassWithoutLiveBlur() {
        val v = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val scheme = schemeFor(null, dark = true, trueBlack = false)
        val glass = StyleState("glass", v, dark = true)
        val solid = barSolidTint(glass, liveBlur = useLiveBlur(30), scheme = scheme)
        assertNotNull(solid)
        assertEquals(1f, solid!!.alpha)
        assertEquals(windowTintFor(glass, scheme.surfaceContainerLow, scheme), solid)
        assertEquals(null, barSolidTint(glass, liveBlur = useLiveBlur(31), scheme = scheme))
        assertEquals(null, barSolidTint(StyleState("current", null), liveBlur = false, scheme = scheme))
        assertEquals(null, barSolidTint(StyleState("glass", null), liveBlur = false, scheme = scheme))
    }
}
