package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The colour maths is a port of squigmatch/band_colours.py; the expected colours below come from that module. */
class BandColoursTest {
    @Test
    fun spectrumGivesTheSameTwelveColoursAsThePc() {
        assertEquals(
            listOf(
                "#D03F45", "#C76303", "#BA7E00", "#9C9A00", "#62B62C", "#0AC392",
                "#00C6D9", "#71C1FF", "#A7C0FF", "#C8C3FF", "#E9C4FF", "#FFCEE4",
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
        val ramp = gradientColours(BUILTIN_SCHEMES.getValue("Spectrum"), 2).map(::argbOf)
        assertEquals(listOf(ramp[1], ramp[0]), colours)
        assertTrue(colours.all { it ushr 24 == 0xFFL })
    }
}
