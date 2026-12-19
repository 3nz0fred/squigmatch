package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The theme engine's rules, over every preset in themes.json plus an Amber theme, in Dark, Black and Light. */
class ThemeRulesTest {
    private val amber = ThemeSpec(name = "Amber", seed = "#E8A317", id = "amber", level = 1)
    private val presets = ThemeSpecs.presets(readBundledText("themes.json"))
    private val specs = presets + amber
    private val modes = SmMode.entries

    private fun every(check: (ThemeSpec, SmMode, SmPalette) -> Unit) {
        for (s in specs) for (m in modes) check(s, m, SmPalette.build(s, m))
    }

    private fun c(a: String, b: String) = ThemeRules.contrast(a, b)

    @Test fun presetsAreLoaded() {
        assertTrue(presets.size >= 7, "presets: ${presets.map { it.id }}")
        assertTrue(presets.any { it.id == "high-contrast" } && presets.any { it.id == "mono" })
        assertEquals(1, amber.colourfulness)
    }

    // ---- legibility

    @Test fun bodyAndMutedTextReachFourPointFiveOnEverySurface() = every { s, m, p ->
        for ((name, bg) in listOf("bg" to p.bg, "s1" to p.s1, "s2" to p.s2, "s3" to p.s3, "pressed" to p.pressed)) {
            assertTrue(c(p.tx, bg) >= 4.5, "${s.id} $m body on $name ${c(p.tx, bg)}")
            assertTrue(c(p.tx2, bg) >= 4.5, "${s.id} $m muted on $name ${c(p.tx2, bg)}")
        }
    }

    @Test fun signalAsTextReachesThreeOnThePanels() = every { s, m, p ->
        assertTrue(c(p.acText, p.s1) >= 3.0, "${s.id} $m signal on panel ${c(p.acText, p.s1)}")
        assertTrue(c(p.acText, p.bg) >= 3.0, "${s.id} $m signal on window ${c(p.acText, p.bg)}")
        // whatever carries on/value state (switch track, slider fill) is outlined in a tone that reaches 3:1 on the panel, in every mode
        assertTrue(c(p.acOutline, p.s1) >= 3.0, "${s.id} $m fill outline on panel ${c(p.acOutline, p.s1)}")
        if (m != SmMode.Light) assertEquals(p.ac, p.acOutline, "${s.id} $m dark fills carry themselves")
    }

    @Test fun textOnTheSignalAndOnTheSelectedFillIsLegibleInEveryState() = every { s, m, p ->
        for ((name, fill) in listOf("ac" to p.ac, "hover" to p.acHover, "pressed" to p.acPressed))
            assertTrue(c(p.onAc, fill) >= 4.5, "${s.id} $m onAc on $name ${c(p.onAc, fill)}")
        for ((name, fill) in listOf("acs" to p.acs, "hover" to p.acsHover, "pressed" to p.acsPressed))
            assertTrue(c(p.onAcs, fill) >= 4.5, "${s.id} $m onAcs on $name ${c(p.onAcs, fill)}")
    }

    @Test fun statusColoursAreLegibleOnThePanel() = every { s, m, p ->
        assertTrue(c(p.ok, p.s1) >= 3.0, "${s.id} $m ok ${c(p.ok, p.s1)}")
        assertTrue(c(p.warn, p.s1) >= 3.0, "${s.id} $m warn ${c(p.warn, p.s1)}")
        assertTrue(c(p.bad, p.s1) >= 3.0, "${s.id} $m bad ${c(p.bad, p.s1)}")
    }

    @Test fun surfacesAreLiftedInSteps() = every { s, m, p ->
        assertTrue(c(p.s1, p.bg) >= 1.03, "${s.id} $m panel vs window ${c(p.s1, p.bg)}")
        assertTrue(c(p.s2, p.s1) >= 1.03, "${s.id} $m control vs panel ${c(p.s2, p.s1)}")
        assertNotEquals(p.s2, p.s3, "${s.id} $m hover must differ from the control")
        assertNotEquals(p.s3, p.pressed, "${s.id} $m pressed must differ from hover")
        assertTrue(c(p.line3, p.s1) >= 1.3, "${s.id} $m strong line ${c(p.line3, p.s1)}")
    }

    @Test fun glassKeepsTextLegibleOverTheStrongestWash() = every { s, m, _ ->
        val p = SmPalette.build(s, m, SmMaterial.Glass)
        for (panel in p.glassPanels()) {
            assertTrue(c(p.tx, panel) >= 4.5, "${s.id} $m glass body ${c(p.tx, panel)} on $panel")
            assertTrue(c(p.tx2, panel) >= 4.5, "${s.id} $m glass muted ${c(p.tx2, panel)} on $panel")
            assertTrue(c(p.acText, panel) >= 3.0, "${s.id} $m glass signal ${c(p.acText, panel)} on $panel")
        }
        assertTrue(p.glassFill.alpha >= (if (m == SmMode.Light) 0.62 else 0.58) && p.glassFill.alpha <= 1.0, "${s.id} $m alpha ${p.glassFill.alpha}")
    }

    @Test fun theTonalFillIsDarkerWhenPressed() = every { s, m, p ->
        val lum = app.squigmatch.shared.ui.theme.Tonal::luminance
        assertTrue(lum(p.acsPressed) < lum(p.acs), "${s.id} $m tonal pressed ${p.acsPressed} vs ${p.acs}")
    }

    @Test fun legibleMovesAWeakColourUntilItPasses() {
        val weak = "#777777"
        val fixed = ThemeRules.legible(weak, listOf("#FFFFFF"), 4.5, "#000000")
        assertTrue(c(fixed, "#FFFFFF") >= 4.5)
        assertEquals("#111111", ThemeRules.legible("#111111", listOf("#FFFFFF"), 4.5, "#000000"), "an already legible colour is unchanged")
    }

    // ---- the light-mode signal split

    @Test fun lightModeSplitsTheSignalIntoABrighterFillAndADarkerText() {
        for (s in specs) {
            val p = SmPalette.build(s, SmMode.Light)
            assertNotEquals(p.ac, p.acText, "${s.id} light fill and text must differ")
            assertTrue(app.squigmatch.shared.ui.theme.Tonal.luminance(p.ac) > app.squigmatch.shared.ui.theme.Tonal.luminance(p.acText), "${s.id} light fill is brighter than the text tone")
        }
    }

    @Test fun darkAndBlackUseOneToneForFillAndText() {
        for (s in specs) for (m in listOf(SmMode.Dark, SmMode.Black)) {
            val p = SmPalette.build(s, m)
            assertEquals(p.ac, p.acText, "${s.id} $m")
        }
    }

    @Test fun lightFillIsTheLightMixOfTheTextAndTheDarkSignal() {
        val s = amber
        val text = ThemeRules.signal(s, SmMode.Light)
        val fill = ThemeRules.signalFill(s, SmMode.Light, text)
        assertEquals(app.squigmatch.shared.ui.theme.Tonal.mix(text, ThemeRules.signal(s, SmMode.Dark), 0.62), fill)
        assertEquals(text, ThemeRules.signalFill(s, SmMode.Dark, text), "dark keeps the signal")
    }

    // ---- neutral and high-contrast signal colours

    @Test fun neutralThemesGetTheWindowsAccent() {
        val neutral = presets.filter { it.colourfulness == 0 && it.id != "high-contrast" }
        assertTrue(neutral.isNotEmpty())
        for (s in neutral) {
            assertEquals("#60CDFF", ThemeRules.signal(s, SmMode.Dark), s.id)
            assertEquals("#60CDFF", ThemeRules.signal(s, SmMode.Black), s.id)
            assertEquals("#005FB8", ThemeRules.signal(s, SmMode.Light), s.id)
        }
    }

    @Test fun highContrastUsesCyanAndYellow() {
        val hc = presets.single { it.id == "high-contrast" }
        assertEquals("#6CE7FF", ThemeRules.signal(hc, SmMode.Dark))
        assertEquals("#6CE7FF", ThemeRules.signal(hc, SmMode.Black))
        assertEquals("#0040C0", ThemeRules.signal(hc, SmMode.Light))
        for (m in modes) {
            val p = SmPalette.build(hc, m)
            val yellow = if (m == SmMode.Light) "#8A5A00" else "#FFD54A"
            assertEquals(yellow, p.sourceCurve, "high contrast source curve in $m")
        }
    }

    @Test fun colourfulThemesUseTheirPrimary() {
        for (s in specs.filter { it.colourfulness > 0 && it.id != "high-contrast" }) for (m in modes) {
            val p = ThemeRules.roles(s, m).getValue("primary")
            assertEquals(p, ThemeRules.signal(s, m), "${s.id} $m")
        }
    }

    @Test fun everyThemeHasASignalWithAHue() = every { s, m, p ->
        assertTrue(ThemeRules.sat(p.acText) > 0.15, "${s.id} $m has a colourful signal: ${p.acText}")
    }

    // ---- hue maths

    @Test fun hueAndNearAreAFaithfulPortOfThePrototype() {
        assertEquals(0.0, ThemeRules.hue("#FF0000")!!, 1e-9)
        assertEquals(120.0, ThemeRules.hue("#00FF00")!!, 1e-9)
        assertEquals(240.0, ThemeRules.hue("#0000FF")!!, 1e-9)
        assertNull(ThemeRules.hue("#808080"))
        assertFalse(ThemeRules.near("#808080", "#FF0000"), "greys are never near")
        assertTrue(ThemeRules.near("#FF0000", "#FF6600"), "0 and 24 degrees")
        assertFalse(ThemeRules.near("#FF0000", "#FFAA00"), "0 and 40 degrees")
        assertFalse(ThemeRules.near("#FF0000", "#00FF00"), "0 and 120 degrees")
        assertTrue(ThemeRules.near("#FF0020", "#FF4000"), "350 and 15 degrees")
    }

    // ---- the curve collision fallback

    @Test fun curvesNeverLandWithin28DegreesOfTheSignal() = every { s, m, p ->
        for ((name, curve) in listOf("error" to p.errorCurve, "source" to p.sourceCurve)) {
            val d = ThemeRules.hueDistance(curve, p.acText)
            assertTrue(d == null || d >= 28.0, "${s.id} $m $name curve $curve vs signal ${p.acText}: $d degrees")
        }
    }

    @Test fun anErrorCurveCloseToTheSignalSwapsToAFallback() {
        // a red theme: the error role (red) collides with a red signal
        val red = ThemeSpec(name = "Red", seed = "#E03E52", id = "red", level = 3)
        var swapped = false
        for (m in modes) {
            val roles = ThemeRules.roles(red, m)
            val sig = ThemeRules.signal(red, m, roles)
            val data = ThemeRules.dataColours(red, m, roles, sig)
            if (ThemeRules.near(roles.getValue("error"), sig)) {
                swapped = true
                assertNotEquals(roles.getValue("error"), data.error, "$m should have swapped")
            } else assertEquals(roles.getValue("error"), data.error, "$m keeps its error colour")
            assertFalse(ThemeRules.near(data.error, sig), "$m")
        }
        assertTrue(swapped, "the red theme must collide in at least one mode")
    }

    @Test fun aSourceCurveCloseToTheSignalSwapsToSteelOrYellow() {
        val blue = ThemeSpec(name = "Steel", seed = "#4F7FB0", id = "steel", level = 1, tertiary = "#3F7FD0")
        for (m in modes) {
            val roles = ThemeRules.roles(blue, m)
            val sig = ThemeRules.signal(blue, m, roles)
            val data = ThemeRules.dataColours(blue, m, roles, sig)
            assertFalse(ThemeRules.near(data.source, sig), "$m source ${data.source} vs $sig")
        }
    }

    @Test fun neutralThemesGetAClearSourceHue() {
        for (s in presets.filter { it.colourfulness == 0 && it.id != "high-contrast" }) for (m in modes) {
            val p = SmPalette.build(s, m)
            assertTrue(ThemeRules.sat(p.sourceCurve) >= 0.12, "${s.id} $m source ${p.sourceCurve}")
        }
    }

    // ---- sizing

    @Test fun hitTargetsMeetTheFloors() {
        assertTrue(SmDensity.Desktop.target.value >= 32f)
        assertTrue(SmDensity.Desktop.control.value in 30f..32f)
        assertTrue(SmDensity.Phone.target.value >= 48f)
        assertEquals(SmDensity.Phone, SmDensity.forWidth(Phone360))
        assertEquals(SmDensity.Desktop, SmDensity.forWidth(Desktop1440))
    }

    private val Phone360 = androidx.compose.ui.unit.Dp(360f)
    private val Desktop1440 = androidx.compose.ui.unit.Dp(1440f)
}
