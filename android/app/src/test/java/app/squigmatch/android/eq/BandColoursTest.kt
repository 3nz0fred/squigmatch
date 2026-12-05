package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.random.Random

/** The colour maths is a port of squigmatch/band_colours.py; the expected colours below come from that module. */
class BandColoursTest {
    @Test
    fun spectrumGivesTheSameTwelveColoursAsThePc() {
        assertEquals(
            listOf(
                "#D03F45", "#D16D19", "#D5931A", "#C1C028", "#7ED34F", "#38D7A5",
                "#1ED1E5", "#77C3FF", "#A7C0FF", "#C8C3FF", "#E9C4FF", "#FFCEE4",
            ),
            gradientColours(BUILTIN_SCHEMES.getValue("Spectrum"), 12, light = false),
        )
    }

    @Test
    fun lightThemeAndOtherSchemesMatchThePc() {
        assertEquals(
            listOf("#072FBA", "#00669C", "#0089A0", "#00AD9B", "#4FCB9C"),
            gradientColours(BUILTIN_SCHEMES.getValue("Ocean"), 5, light = true),
        )
        assertEquals(
            listOf("#0077E9", "#4B9BFF", "#8DBFFF", "#C9E0FF"),
            gradientColours(listOf("#0A84FF"), 4, light = false),
        )
        assertEquals(listOf("#FC8723"), gradientColours(BUILTIN_SCHEMES.getValue("Ember"), 1, light = false))
        assertEquals(emptyList<String>(), gradientColours(BUILTIN_SCHEMES.getValue("Ember"), 0))
    }

    @Test
    fun noTwoBandsShareAColourAndLowBandsAreDarker() {
        for (scheme in BUILTIN_SCHEMES.values) for (light in listOf(false, true)) {
            val colours = gradientColours(scheme, MAX_BANDS, light)
            assertEquals(MAX_BANDS, colours.toSet().size)
            val l = colours.map(::lightnessOf)
            assertEquals(l.sorted(), l, "the ramp gets lighter")
        }
        // a one-colour scheme still gives distinct colours for many bands
        assertEquals(30, gradientColours(listOf("#0A84FF"), 30).toSet().size)
    }

    @Test
    fun coloursFollowFrequencyRankNotListOrder() {
        val ramp = gradientColours(BUILTIN_SCHEMES.getValue("Ocean"), 3)
        assertEquals(listOf(ramp[2], ramp[0], ramp[1]), coloursByRank(BUILTIN_SCHEMES.getValue("Ocean"), listOf(5000.0, 100.0, 800.0)))
        // equal frequencies keep list order
        assertEquals(listOf(ramp[0], ramp[1], ramp[2]), coloursByRank(BUILTIN_SCHEMES.getValue("Ocean"), listOf(100.0, 100.0, 100.0)))
    }

    @Test
    fun inkIsDarkOnLightColoursAndWhiteOnDarkOnes() {
        assertEquals(0xFFFFFFFFL, inkFor("#16161A"))
        assertEquals(0xFF16161AL, inkFor("#FFFFFF"))
        assertEquals(0xFF16161AL, inkForArgb(0xFFFFFFFFL))
        assertEquals(0xFF123456L, argbOf("#123456"))
    }

    @Test
    fun stopsAreCheckedAndUpperCased() {
        assertEquals(listOf("#AABBCC", "#001122"), cleanStops(listOf(" #aabbcc", "#001122"), MIN_STOPS))
        assertThrows(IllegalArgumentException::class.java) { cleanStops(listOf("red", "#001122")) }
        assertThrows(IllegalArgumentException::class.java) { cleanStops(listOf("#001122"), MIN_STOPS) }
        assertThrows(IllegalArgumentException::class.java) { cleanStops(List(6) { "#001122" }) }
    }

    @Test
    fun stateListsBuiltInsSavedAndCustomInOrder() {
        val state = BandColourState().withSaved("  My   colours ", listOf("#112233", "#445566"))
        assertEquals(BUILTIN_SCHEMES.keys.toList() + "My colours" + "Custom", state.names)
        assertEquals("My colours", state.scheme)
        assertEquals(listOf("#112233", "#445566"), state.stops())
        assertEquals(BUILTIN_SCHEMES.getValue("Ocean"), state.choose("Ocean").stops())
        assertEquals("My colours", state.choose("Nope").scheme)
    }

    @Test
    fun savedNamesCannotTakeABuiltInName() {
        val state = BandColourState()
        assertThrows(IllegalArgumentException::class.java) { state.withSaved("Ocean", listOf("#112233", "#445566")) }
        assertThrows(IllegalArgumentException::class.java) { state.withSaved("custom", listOf("#112233", "#445566")) }
        assertThrows(IllegalArgumentException::class.java) { state.withSaved("   ", listOf("#112233", "#445566")) }
        assertThrows(IllegalArgumentException::class.java) { state.withSaved("Fine", listOf("#112233")) }
    }

    @Test
    fun deletingTheChosenSchemeFallsBackToTheDefault() {
        val state = BandColourState().withSaved("Mine", listOf("#112233", "#445566"))
        val gone = state.without("Mine")
        assertEquals(DEFAULT_SCHEME, gone.scheme)
        assertFalse("Mine" in gone.names)
        assertEquals(state, state.without("Never saved"))
    }

    @Test
    fun customStopsMakeCustomTheChosenScheme() {
        val state = BandColourState().withCustom(listOf("#112233", "#445566", "#778899"))
        assertEquals(CUSTOM_SCHEME, state.scheme)
        assertEquals(listOf("#112233", "#445566", "#778899"), state.stops())
        assertEquals(state.custom, state.stopsForEditing())
    }

    @Test
    fun editingStopsAreThinnedToFiveAndPaddedToTwo() {
        assertEquals(5, BandColourState().stopsForEditing().size)
        assertEquals(listOf("#0A84FF", "#0A84FF"), BandColourState(scheme = "Mono accent").stopsForEditing())
    }

    @Test
    fun stateSurvivesAJsonRoundTrip() {
        val state = BandColourState().withSaved("Mine", listOf("#112233", "#445566")).withSaved("Other", listOf("#AAAAAA", "#BBBBBB"))
            .withCustom(listOf("#010203", "#040506")).choose("Mine")
        assertEquals(state, parseBandColourState(state.toJson()))
    }

    @Test
    fun badOrMissingJsonFallsBackPartByPart() {
        assertEquals(BandColourState(), parseBandColourState(null))
        assertEquals(BandColourState(), parseBandColourState("not json"))
        assertEquals(BandColourState(), parseBandColourState("[1,2]"))
        val text = """{"scheme": "Ghost", "custom": ["#112233"], "saved": {"Ok": ["#112233","#445566"], "Ocean": ["#112233","#445566"], "Bad": ["x","y"]}}"""
        val state = parseBandColourState(text)
        assertEquals(DEFAULT_SCHEME, state.scheme) // "Ghost" is no scheme
        assertEquals(BandColourState().custom, state.custom) // one stop is too few
        assertEquals(setOf("Ok"), state.saved.keys) // a built-in name and bad colours are dropped
        assertEquals("Ok", parseBandColourState(text.replace("Ghost", "Ok")).scheme)
    }

    @Test
    fun bandColoursComeInBandOrderAsOpaqueArgb() {
        val colours = BandColourState().bandColours(listOf(8000.0, 100.0), light = false)
        val ramp = gradientColours(BUILTIN_SCHEMES.getValue(DEFAULT_SCHEME), 2).map(::argbOf)
        assertEquals(listOf(ramp[1], ramp[0]), colours)
        assertTrue(colours.all { it ushr 24 == 0xFFL })
    }

    @Test
    fun sunriseIsTheDefaultAndMatchesThePc() {
        assertEquals("Sunrise", DEFAULT_SCHEME)
        assertEquals("Sunrise", BandColourState().scheme)
        assertEquals(
            listOf("#715CF3", "#C44DEC", "#FA5ABE", "#FF8F97", "#FFB68F", "#FFD983"),
            gradientColours(BUILTIN_SCHEMES.getValue("Sunrise"), 6, light = false),
        )
    }

    @Test
    fun noBuiltInStopOrRenderedColourIsBrown() {
        assertTrue(isBrownish("#8B5A2B"))
        assertTrue(isBrownish("#808000"))
        assertFalse(isBrownish("#FF7A45"))
        assertFalse(isBrownish("#FFC93C"))
        for ((name, stops) in BUILTIN_SCHEMES) {
            for (c in stops) assertFalse(isBrownish(c), "$name stop $c")
            for (light in listOf(false, true)) for (n in listOf(5, 12)) {
                for (c in gradientColours(stops, n, light)) assertFalse(isBrownish(c), "$name light=$light n=$n $c")
            }
        }
    }

    @Test
    fun builtInSchemesMatchThePythonSource() {
        val candidates = listOf("../../squigmatch/band_colours.py", "../squigmatch/band_colours.py", "squigmatch/band_colours.py")
        val file = candidates.map(::File).firstOrNull { it.exists() } ?: return // not run outside the repo
        val text = file.readText()
        val block = text.substring(text.indexOf("BUILTIN_SCHEMES: dict"), text.indexOf("# OKLab lightness"))
        val py = Regex("""\"([^\"]+)\": \(([^)]*)\)""").findAll(block).associate { m ->
            m.groupValues[1] to Regex("#[0-9A-Fa-f]{6}").findAll(m.groupValues[2]).map { it.value }.toList()
        }
        assertEquals(py.keys.toList(), BUILTIN_SCHEMES.keys.toList())
        assertEquals(py, BUILTIN_SCHEMES.toMap())
        assertTrue(text.contains("DEFAULT_SCHEME = \"$DEFAULT_SCHEME\""))
    }

    @Test
    fun randomStopsKeepTheirConstraints() {
        for (seed in 0 until 300) {
            val stops = randomStops(Random(seed))
            assertTrue(stops.size in 2..4, "$stops")
            assertEquals(stops, randomStops(Random(seed)), "seeded: repeatable")
            for (c in stops) {
                assertFalse(isBrownish(c), "seed $seed $c")
                val (h, s, l) = hslOf(c)
                assertTrue(s in 0.58..0.92 && l in 0.48..0.72, "seed $seed $c s=$s l=$l h=$h")
            }
            assertEquals(stops.size, cleanStops(stops, MIN_STOPS).size)
        }
    }

    private fun hslOf(hex: String): Triple<Double, Double, Double> {
        val v = hex.trimStart('#').chunked(2).map { it.toInt(16) / 255.0 }
        val hi = v.max()
        val lo = v.min()
        val l = (hi + lo) / 2
        val d = hi - lo
        val s = if (d == 0.0) 0.0 else d / (1 - kotlin.math.abs(2 * l - 1))
        return Triple(0.0, s, l)
    }
}
