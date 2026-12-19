package app.squigmatch.android.ui.theme

import app.squigmatch.shared.ui.theme.Blob
import app.squigmatch.shared.ui.theme.GLASS_MIN_CONTRAST
import app.squigmatch.shared.ui.theme.GlassValues
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.ThemeState
import app.squigmatch.shared.ui.theme.composite
import app.squigmatch.shared.ui.theme.contrastRatio

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.ui.theme.LegacyDarkScheme as Dark
import app.squigmatch.shared.ui.theme.schemeFor
import app.squigmatch.shared.ui.theme.glassBackdropPeak
import app.squigmatch.shared.ui.theme.glassBackdrops
import app.squigmatch.shared.ui.theme.glassSafeTextColor
import app.squigmatch.shared.ui.theme.glassPanelAlpha
import app.squigmatch.shared.ui.theme.themeUnreadable
import app.squigmatch.shared.ui.theme.isThemeReadable
import app.squigmatch.shared.ui.theme.visibleGallery
import app.squigmatch.shared.ui.theme.fallbackThemeIdIfUnreadable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    @Test fun visibleGalleryExcludesUnreadableCustomWhileKeepingPresets() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        val glass = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val customGood = ThemeSpec("Good", "#2D6FD2")
        val customBad = ThemeSpec("Odd", "#E03E52", variant = "colourful")
        val state = ThemeState(presets, listOf(customGood, customBad))
        val presetIds = presets.map { it.id }

        // Real readability keeps all 7 presets in every combination (and with glass == null, Flat still runs).
        for (appTheme in listOf("light", "dark", "black")) {
            for (systemDark in listOf(false, true)) {
                for (g in listOf(null, glass)) {
                    for (isGlass in listOf(false, true)) {
                        val shown = visibleGallery(state.gallery, isGlass, appTheme, systemDark, g)
                        assertTrue(
                            presetIds.all { id -> shown.any { it.id == id } },
                            "missing preset for appTheme=$appTheme systemDark=$systemDark isGlass=$isGlass glass=${g != null}",
                        )
                    }
                }
            }
        }

        // An unreadable custom theme is filtered out in the failing look, while presets stay and active custom selection falls back to Slate.
        val rule: (ThemeSpec, Boolean, Boolean, Boolean, GlassValues?) -> Boolean = { spec, isGlass, dark, black, g ->
            !(spec.name == "Odd" && isGlass) && isThemeReadable(spec, isGlass, dark, black, g)
        }
        val flatShown = visibleGallery(state.gallery, isGlass = false, appTheme = "dark", systemDark = false, glass = glass, readable = rule)
        assertEquals(presets + listOf(customGood, customBad), flatShown)

        for (appTheme in listOf("light", "dark", "black")) {
            for (systemDark in listOf(false, true)) {
                val glassShown = visibleGallery(state.gallery, isGlass = true, appTheme = appTheme, systemDark = systemDark, glass = glass, readable = rule)
                assertEquals(presets + listOf(customGood), glassShown, "appTheme=$appTheme systemDark=$systemDark")
                assertFalse(glassShown.any { it.name == "Odd" })
            }
        }

        assertEquals(
            "custom:Odd",
            fallbackThemeIdIfUnreadable("custom:Odd", state, isGlass = false, appTheme = "dark", systemDark = false, glass = glass, readable = rule),
        )
        assertEquals(
            "default",
            fallbackThemeIdIfUnreadable("custom:Odd", state, isGlass = true, appTheme = "dark", systemDark = false, glass = glass, readable = rule),
        )
        assertEquals(
            "custom:Good",
            fallbackThemeIdIfUnreadable("custom:Good", state, isGlass = true, appTheme = "dark", systemDark = false, glass = glass, readable = rule),
        )
        assertEquals(
            "sunset",
            fallbackThemeIdIfUnreadable("sunset", state, isGlass = true, appTheme = "dark", systemDark = false, glass = glass, readable = rule),
        )
    }

    @Test fun themeUnreadableCatchesGlassSpecificFailures() {
        val glass = StyleSpecs.parse(SHARED_STYLES.readText())!!
        val borderGrey = Color(0xFF757575) // ~4.61:1 on White and ~4.56:1 on Black
        val midGrey = Color(0xFF767676)    // ~4.54:1 on White and ~4.63:1 on Black

        // 1. onSurface over Glass wash: Flat passes, but a bright blob over a grey window drops onSurface below 4.5:1.
        val washScheme = Dark.copy(
            primary = Color.White, onPrimary = Color.Black,
            secondary = Color.White, onSecondary = Color.Black,
            tertiary = Color.Black, onTertiary = Color.White,
            error = Color.Black, onError = Color.White,
            primaryContainer = Color.Black, onPrimaryContainer = Color.White,
            secondaryContainer = Color.Black, onSecondaryContainer = Color.White,
            tertiaryContainer = Color.Black, onTertiaryContainer = Color.White,
            errorContainer = Color.Black, onErrorContainer = Color.White,
            background = borderGrey, surface = borderGrey,
            surfaceContainerLow = borderGrey, surfaceContainerHigh = borderGrey, surfaceContainerHighest = borderGrey,
            onSurface = Color.White, onSurfaceVariant = Color.Black,
            inverseSurface = Color.Black, inverseOnSurface = Color.White,
        )
        assertEquals(emptyList<String>(), themeUnreadable(washScheme, isGlass = false, dark = true, glass = glass))
        val washFailures = themeUnreadable(washScheme, isGlass = true, dark = true, glass = glass)
        assertTrue("onSurface over Glass wash" in washFailures, "$washFailures")

        // 2. panel text over Glass panel: onSurface stays readable over wash, but onSurfaceVariant fails over composited panel.
        val panelScheme = Dark.copy(
            primary = Color.White, onPrimary = Color.Black,
            secondary = Color.White, onSecondary = Color.Black,
            tertiary = Color.White, onTertiary = Color.Black,
            error = Color.White, onError = Color.Black,
            primaryContainer = Color.Black, onPrimaryContainer = Color.White,
            secondaryContainer = Color.Black, onSecondaryContainer = Color.White,
            tertiaryContainer = Color.Black, onTertiaryContainer = Color.White,
            errorContainer = Color.Black, onErrorContainer = Color.White,
            background = Color.Black, surface = Color.Black,
            surfaceContainerLow = Color.Black, surfaceContainerHigh = Color.Black, surfaceContainerHighest = Color.Black,
            onSurface = Color.White, onSurfaceVariant = borderGrey, outline = Color.White,
            inverseSurface = Color.Black, inverseOnSurface = Color.White,
        )
        assertEquals(emptyList<String>(), themeUnreadable(panelScheme, isGlass = false, dark = true, glass = glass))
        val panelFailures = themeUnreadable(panelScheme, isGlass = true, dark = true, glass = glass)
        assertFalse("onSurface over Glass wash" in panelFailures, "$panelFailures")
        assertTrue("panel text over Glass panel" in panelFailures, "$panelFailures")

        // 3. fill text on Glass fill: midGrey reads on Black panel and White fill in Flat, but fails on composited fill in Glass.
        val fillScheme = Dark.copy(
            primary = Color.White, onPrimary = Color.Black,
            secondary = Color.Black, onSecondary = Color.White,
            tertiary = Color.White, onTertiary = Color.Black,
            error = midGrey, onError = Color.Black,
            primaryContainer = Color.Black, onPrimaryContainer = Color.White,
            secondaryContainer = Color.Black, onSecondaryContainer = Color.White,
            tertiaryContainer = Color.Black, onTertiaryContainer = Color.White,
            errorContainer = Color.Black, onErrorContainer = Color.White,
            background = Color.Black, surface = Color.Black,
            surfaceContainerLow = Color.Black, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.Black,
            onSurface = midGrey, onSurfaceVariant = midGrey, outline = midGrey,
            inverseSurface = Color.Black, inverseOnSurface = Color.White,
        )
        assertEquals(emptyList<String>(), themeUnreadable(fillScheme, isGlass = false, dark = true, glass = glass))
        val fillFailures = themeUnreadable(fillScheme, isGlass = true, dark = true, glass = glass)
        assertTrue("fill text on Glass fill" in fillFailures, "$fillFailures")

        val blackBlobGlass = glass.copy(backdrop = glass.backdrop.copy(blobs = listOf(Blob("secondary", 0.5, 0.5, 0.5))))
        assertEquals(
            listOf("fill text on Glass fill"),
            themeUnreadable(fillScheme, isGlass = true, dark = true, glass = blackBlobGlass),
        )
    }

    @Test fun sheenButtonGradientPreservesContrastInDarkAndLight() {
        val cases = listOf(
            // (accent, onAccent, dark)
            Triple(Color(0xFFA8C7FF).toArgb(), Color(0xFF0A305F).toArgb(), true),   // Slate dark
            Triple(Color(0xFF415F91).toArgb(), Color.White.toArgb(), false),        // Slate light (clamps 0.18 -> 0.15)
            Triple(Color(0xFF767676).toArgb(), Color.White.toArgb(), true),         // Borderline dark: clamps to 0.0
            Triple(Color(0xFF767676).toArgb(), Color.White.toArgb(), false),        // Borderline light: clamps to 0.0
            Triple(Color(0xFF0B79C4).toArgb(), Color.White.toArgb(), false),        // Ocean light
            Triple(Color(0xFF8FCEF9).toArgb(), Color(0xFF053352).toArgb(), true),   // Ocean dark
        )
        for ((accent, onAccent, dark) in cases) {
            val alpha = DepthDefaults.sheenAlpha(accent, onAccent, dark)
            for (y in listOf(0f, 0.15f, 0.30f, DepthDefaults.SHEEN_STOP, 1f)) {
                val stepAlpha = if (y < DepthDefaults.SHEEN_STOP) {
                    alpha * (1f - y / DepthDefaults.SHEEN_STOP)
                } else {
                    0f
                }
                val bg = composite(0xFFFFFFFF.toInt(), stepAlpha.toDouble(), accent)
                val ratio = contrastRatio(bg, onAccent)
                assertTrue(
                    ratio >= GLASS_MIN_CONTRAST,
                    "dark=$dark y=$y alpha=$alpha stepAlpha=$stepAlpha ratio=$ratio",
                )
            }
        }
        assertEquals(0f, DepthDefaults.sheenAlpha(Color(0xFF767676).toArgb(), Color.White.toArgb(), dark = true))
        assertEquals(0f, DepthDefaults.sheenAlpha(Color(0xFF767676).toArgb(), Color.White.toArgb(), dark = false))
    }

    @Test fun glassSafeTextColorAchievesContrastOnSunsetAndColourfulLightPanels() {
        val presets = ThemeSpecs.presets(SHARED_THEMES.readText())
        val glass = StyleSpecs.parse(SHARED_STYLES.readText())!!
        for (id in listOf("sunset", "colourful")) {
            val spec = presets.first { it.id == id }
            val scheme = schemeFor(spec, dark = false, trueBlack = false)
            val peak = glassBackdropPeak(scheme, glass, spec.colourfulness)
            assertEquals(0.55, peak, 1e-6, id)
            val alpha = glassPanelAlpha(scheme, dark = false, glass, spec.colourfulness)
            assertEquals(0.75, alpha, 1e-6, id)
            val backs = glassBackdrops(scheme, glass, peak)
            val panel = scheme.surfaceContainerLow.toArgb()
            val panelSurfaces = backs.map { composite(panel, alpha, it) }
            for ((role, color) in listOf(
                "primary" to scheme.primary,
                "tertiary" to scheme.tertiary,
                "error" to scheme.error,
                "outline" to scheme.outline,
            )) {
                val safe = glassSafeTextColor(color, scheme, dark = false, isGlass = true).toArgb()
                for (surface in panelSurfaces) {
                    val ratio = contrastRatio(safe, surface)
                    assertTrue(ratio >= GLASS_MIN_CONTRAST - 1e-9, "$id $role ratio=$ratio")
                }
            }
            assertEquals(scheme.primary, glassSafeTextColor(scheme.primary, scheme, dark = false, isGlass = false))
        }
    }
}
