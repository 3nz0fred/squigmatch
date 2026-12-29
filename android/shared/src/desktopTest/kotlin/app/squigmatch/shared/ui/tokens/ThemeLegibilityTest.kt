package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.ThemeRandom
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** The check the theme editor runs on what the design system would draw: text at 4.5:1 and signals at 3:1 in all six looks. */
class ThemeLegibilityTest {
    private val presets = ThemeSpecs.presets(readBundledText("themes.json"))

    private fun failures(specs: List<ThemeSpec>): List<String> = specs.flatMap { spec ->
        ThemeLegibility.LOOKS.flatMap { (material, mode) ->
            ThemeLegibility.failingPairs(SmPalette.build(spec, mode, material)).map { "${spec.name} ${spec.seed} ${spec.variant} ${spec.contrast} $mode $material: $it" }
        }
    }

    @Test fun thereAreSixLooksWithPlainNames() {
        assertEquals(
            listOf("Flat Dark", "Flat Black", "Flat Light", "Glass Dark", "Glass Black", "Glass Light"),
            ThemeLegibility.LOOKS.map { ThemeLegibility.lookName(it.first, it.second) },
        )
    }

    @Test fun everyPresetPasses() = assertEquals(emptyList<String>(), failures(presets).take(20))

    @Test fun twoHundredSeededRandomThemesPass() {
        val random = Random(20261223)
        var spec = ThemeSpec(name = "My theme", seed = "#0B79C4")
        val themes = List(200) { ThemeRandom.next(spec, random).also { spec = it } }
        assertEquals(200, themes.size)
        assertTrue(themes.map { it.seed }.toSet().size >= 18, "the seeds vary")
        assertEquals(setOf("standard", "colourful", "mono"), themes.map { it.variant }.toSet())
        val bad = failures(themes)
        assertEquals(emptyList<String>(), bad.take(20), "${bad.size} failing pairs")
    }

    @Test fun anyHexSeedWithAnyStyleAndContrastPasses() {
        // the editor's hex field and sliders allow any colour, not only the wheel
        val random = Random(7)
        fun hex() = "#%06X".format(random.nextInt(0x1000000))
        val themes = List(600) { i ->
            ThemeSpec(
                name = "t$i", seed = hex(), secondary = if (i % 3 == 0) hex() else null, tertiary = if (i % 4 == 0) hex() else null,
                variant = ThemeSpecs.VARIANTS[i % 3], contrast = listOf("standard", "medium", "high")[(i / 3) % 3],
            )
        }
        val bad = failures(themes)
        assertEquals(emptyList<String>(), bad.take(20), "${bad.size} failing pairs")
    }

    @Test fun aPaletteWithUnreadableTextIsReportedPairByPair() {
        val p = SmPalette.build(presets.first(), SmMode.Light, SmMaterial.Flat)
        val found = ThemeLegibility.failingPairs(p.copy(tx = p.bg, acText = p.s1))
        assertTrue("text on the window" in found, "$found")
        assertTrue("accent on a panel" in found, "$found")
    }

    @Test fun theWarningNamesTheLooks() {
        assertEquals(null, ThemeLegibility.warning(emptyList()))
        assertEquals("This can't be saved: its text would be hard to read in Flat Light, Glass Light.", ThemeLegibility.warning(listOf("Flat Light", "Glass Light")))
    }

    @Test fun randomiseChangesTheColourAndKeepsTheRest() {
        val start = ThemeSpec(name = "Mine", seed = ThemeRandom.SEEDS[0], secondary = "#112233", tertiary = "#445566", contrast = "high", mode = "dark", trueBlack = true, id = "x", level = 0)
        repeat(50) {
            val next = ThemeRandom.next(start, Random(it))
            assertTrue(next.seed in ThemeRandom.SEEDS && next.seed != start.seed, next.seed)
            assertEquals(listOf("Mine", null, null, "high", "dark", true, null, null), listOf(next.name, next.secondary, next.tertiary, next.contrast, next.mode, next.trueBlack, next.id, next.level))
        }
        assertEquals(20, ThemeRandom.SEEDS.size)
    }
}
