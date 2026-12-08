package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class EqPersistTest {
    private fun fcsAndQ(n: Int) = spreadBands(n).map { it.fc } to spreadBands(n).map { it.q }.toSet()

    @Test
    fun spreadMatchesThePcsSpreadBands() {
        // Expected values from squigmatch.manual_eq.spread_bands
        assertEquals(listOf(630.0) to setOf(0.1), fcsAndQ(1))
        assertEquals(listOf(110.0, 3600.0) to setOf(0.18), fcsAndQ(2))
        assertEquals(listOf(63.0, 630.0, 6300.0) to setOf(0.35), fcsAndQ(3))
        assertEquals(listOf(40.0, 160.0, 630.0, 2500.0, 10000.0) to setOf(0.67), fcsAndQ(5))
        assertEquals(
            listOf(28.0, 56.0, 110.0, 220.0, 450.0, 890.0, 1800.0, 3600.0, 7100.0, 14000.0) to setOf(1.42), fcsAndQ(10),
        )
        assertEquals(
            listOf(27.0, 47.0, 84.0, 150.0, 270.0, 470.0, 840.0, 1500.0, 2700.0, 4700.0, 8400.0, 15000.0) to setOf(1.71),
            fcsAndQ(12),
        )
        assertTrue(spreadBands(0).isEmpty())
    }

    @Test
    fun spreadBandsAreFlatEnabledPeaksInRange() {
        for (n in 1..MAX_BANDS) {
            val bands = spreadBands(n)
            assertEquals(n, bands.size)
            assertEquals(n, bands.map { it.fc }.toSet().size)
            assertEquals(bands.map { it.fc }.sorted(), bands.map { it.fc })
            assertTrue(bands.all { it.type == "PK" && it.gain == 0.0 && it.enabled && it.fc in FC_MIN..FC_MAX })
        }
    }

    @Test
    fun fullResetKeepsTheBandCountAndZeroesThePreamp() {
        val state = EqState(
            bands = listOf(EqBand("LSC", 90.0, 4.0, 0.7, false), EqBand("PK", 2000.0, -3.0, 2.0), EqBand("HSC", 9000.0, 2.0, 0.5)),
            preamp = -5.0, selected = 2,
        )
        val reset = state.fullReset()
        assertEquals(3, reset.bands.size)
        assertEquals(0.0, reset.preamp)
        assertEquals(spreadBands(3), reset.bands)
        assertEquals(0, reset.selected)
        assertTrue(reset.isFullyReset)
        assertFalse(state.isFullyReset)
        assertEquals(EqState(), EqState().fullReset())
        assertTrue(EqState().isFullyReset)
    }

    @Test
    fun fullResetIsOneUndoStep() {
        val session = EqSession(EqState(bands = listOf(EqBand(fc = 300.0, gain = 5.0)), preamp = -2.0))
        session.fullReset()
        assertEquals(spreadBands(1), session.state.bands)
        session.undo()
        assertEquals(300.0, session.state.bands[0].fc)
        assertEquals(-2.0, session.state.preamp)
    }

    @Test
    fun clearAllForgetsNothingButUndoRecoversEverything() {
        val session = EqSession(EqState(bands = listOf(EqBand(fc = 5000.0), EqBand(fc = 100.0), EqBand(fc = 800.0)), preamp = -3.0))
        assertEquals(3, session.clearAll())
        assertTrue(session.state.bands.isEmpty())
        assertEquals(0.0, session.state.preamp)
        session.addBand()
        assertEquals(listOf(20.0), session.state.bands.map { it.fc })   // starts again at the first set point
        session.undo()
        session.undo()
        assertEquals(3, session.state.bands.size)
        assertEquals(-3.0, session.state.preamp)
        assertEquals(0, EqSession().clearAll())
    }

    @Test
    fun insertAtAddsASelectedFlatBandAndRefusesWhenFull() {
        val session = EqSession()
        assertTrue(session.insertAt(1234.5))
        assertEquals(1234.5, session.state.bands.single().fc)
        assertEquals(0, session.state.selected)
        repeat(MAX_BANDS - 1) { assertTrue(session.insertAt(100.0 + it)) }
        assertFalse(session.insertAt(5000.0))
        assertEquals(MAX_BANDS, session.state.bands.size)
    }

    @Test
    fun typedFrequenciesAreValidated() {
        assertEquals(1000.0, parseFrequency("1000"))
        assertEquals(2500.5, parseFrequency(" 2500,5 Hz "))
        assertEquals(20.0, parseFrequency("20"))
        assertEquals(20000.0, parseFrequency("20000"))
        assertNull(parseFrequency("19.9"))
        assertNull(parseFrequency("20001"))
        assertNull(parseFrequency("abc"))
        assertNull(parseFrequency(""))
        assertNull(parseFrequency("NaN"))
        assertNull(parseFrequency("Infinity"))
    }

    @Test
    fun eqSurvivesAJsonRoundTrip() {
        val state = EqState(
            bands = listOf(EqBand("LSC", 105.0, 4.5, 0.71, true), EqBand("PK", 2500.0, -3.2, 1.2, false), EqBand("HSC", 9000.0, 1.0, 0.5)),
            preamp = -4.5, selected = 0,
        )
        assertEquals(state, eqStateFromJson(state.toJson()))
    }

    @Test
    fun theJsonHasThePcShape() {
        val text = EqState(bands = listOf(EqBand(fc = 500.0)), preamp = -1.0).toJson()
        assertTrue(""""preamp":-1.0""" in text)
        assertTrue(""""type":"PK"""" in text && """"enabled":true""" in text)
    }

    @Test
    fun anEqFromAnotherSourceIsClampedAndCapped() {
        val bands = List(20) { """{"type":"PK","fc":${50 + it},"gain":99,"q":0}""" }.joinToString(",")
        val state = eqStateFromJson("""{"preamp": -99, "bands": [$bands], "extra": 1}""")!!
        assertEquals(MAX_BANDS, state.bands.size)
        assertEquals(GAIN_LIMIT, state.bands[0].gain)
        assertEquals(Q_MIN, state.bands[0].q)
        assertEquals(PREAMP_MIN, state.preamp)
        // a band left without fields takes the defaults, as on the PC
        assertEquals(EqBand(), eqStateFromJson("""{"bands": [{}]}""")!!.bands[0])
    }

    @Test
    fun unreadableTextGivesNull() {
        assertNull(eqStateFromJson(null))
        assertNull(eqStateFromJson(""))
        assertNull(eqStateFromJson("{broken"))
        assertNull(eqStateFromJson("[1]"))
    }

    @Test
    fun filesRoundTripAndMissingOrDamagedFilesAreHarmless(@TempDir dir: File) {
        val eqFile = File(dir, "sub/manual-eq.json")
        assertNull(loadEqState(eqFile))
        val state = EqState(bands = listOf(EqBand(fc = 700.0, gain = 2.0)), preamp = -2.0, selected = 0)
        assertTrue(saveEqState(eqFile, state))
        assertEquals(state, loadEqState(eqFile))
        assertFalse(File(dir, "sub/manual-eq.json.tmp").exists())
        eqFile.writeText("garbage")
        assertNull(loadEqState(eqFile))

        val colourFile = File(dir, "band-colours.json")
        assertEquals(BandColourState(), loadBandColours(colourFile))
        val colours = BandColourState().withSaved("Mine", listOf("#112233", "#445566"))
        assertTrue(saveBandColours(colourFile, colours))
        assertEquals(colours, loadBandColours(colourFile))
    }
}
