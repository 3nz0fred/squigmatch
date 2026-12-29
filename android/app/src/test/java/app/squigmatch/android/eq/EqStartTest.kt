package app.squigmatch.android.eq

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.Settings
import app.squigmatch.shared.SideState
import app.squigmatch.shared.eq.EqLayer
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import app.squigmatch.shared.eq.eqLayerBands
import app.squigmatch.shared.eq.eqOutputBands
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Start from, the shape-and-tone layer, what leaves the editor, and what is saved. */
class EqStartTest {
    private val own = EqBand("PK", 1000.0, 4.0, 2.0)
    private fun session(vararg bands: EqBand, preamp: Double = 0.0) =
        EqSession(EqState(bands.toList(), preamp, if (bands.isEmpty()) -1 else 0))
    private fun tenBands() = List(10) { EqBand("PK", 100.0 * (it + 1), 1.0, 1.0) }

    @Test
    fun aNewEqAndBlankAreFiveFlatBandsWithAvoidClippingOn() {
        val new = eqBlankEqState()
        assertEquals(5, new.bands.size)
        assertTrue(new.bands.all { it.gain == 0.0 })
        assertEquals(0.0, new.clipBase)
        val s = session(own, preamp = -3.0)
        assertFalse(s.autoClip)
        assertTrue(s.load(eqBlankEqState(), clip = true))
        assertTrue(s.autoClip)
        assertEquals(new.bands, s.state.bands)
    }

    @Test
    fun startingFromClearsTheLayerSetsRestoreAndIsOneUndoStep() {
        val s = session(own)
        assertTrue(s.setShape("bass_lift"))
        assertTrue(s.load(EqState(listOf(own.copy(fc = 200.0)), -2.0, 0)))
        assertTrue(s.state.layer.isEmpty)
        assertEquals(s.state, s.loaded)
        s.undo()
        assertEquals("bass_lift", s.state.layer.shape)
        assertEquals(listOf(own), s.state.bands)
        assertTrue(s.canUndo)          // only the shape is left to undo
        s.undo()
        assertFalse(s.canUndo)
    }

    @Test
    fun loadingTheSameEqAgainLeavesNothingToUndo() {
        val s = session(own)
        assertFalse(s.load(EqState(listOf(own), 0.0, 0)))
        assertFalse(s.canUndo)
    }

    @Test
    fun aShapeNeverMovesTheRestorePoint() {
        val s = session(own)
        s.load(EqState(listOf(own.copy(fc = 500.0)), 0.0, 0))
        val loaded = s.loaded
        s.setShape("v")
        s.setTone("bass", 3.0)
        assertEquals(loaded, s.loaded)
        assertTrue(s.canRestore)
        s.restore()
        assertTrue(s.state.layer.isEmpty)
        assertEquals(500.0, s.state.bands[0].fc)
    }

    @Test
    fun aShapeLeavesTheOwnBandsAloneAndGoesOutWithThem() {
        val s = session(own, EqBand("PK", 3000.0, 0.0, 1.0))
        s.setShape("bass_lift")
        assertEquals(2, s.state.bands.size)
        val layer = eqLayerBands(s.state.layer).bands
        assertEquals(eqOutputBands(s.state.bands.map { it.toShared() }, layer).map { it.toAppBand() }, s.state.outputBands)
        assertEquals(listOf(1000.0, 105.0), s.state.outputBands.map { it.fc })   // the flat own band stays behind
        assertEquals(s.state.outputBands.size, s.state.toOutputDocument().bands.size)
        assertEquals(2, s.state.toDocument().bands.size)
    }

    @Test
    fun aSliderDragIsOneUndoStep() {
        val s = session(own)
        s.beginEdit(); s.setTone("bass", 1.0); s.setTone("bass", 2.5); s.setTone("bass", 4.0); s.endEdit()
        assertEquals(4.0, s.state.layer.tone("bass"))
        s.undo()
        assertTrue(s.state.layer.isEmpty)
        assertFalse(s.canUndo)
    }

    @Test
    fun resetTonesKeepsTheShape() {
        val s = session(own)
        s.setShape("l"); s.setTone("bass", 2.0); s.setTone("treble", -1.0)
        s.resetTones()
        assertEquals("l", s.state.layer.shape)
        assertTrue(s.state.layer.tones.isEmpty())
    }

    @Test
    fun avoidClippingFollowsTheCombinedPeakByTheSharedRule() {
        val s = EqSession(EqState())
        s.setAutoClip(true)
        s.setTone("bass", 5.0)
        assertEquals(s.state.core.curvePeak(), s.state.curvePeak())
        assertTrue(s.state.preamp + s.state.curvePeak() <= 0.001, "preamp ${s.state.preamp}")
        assertTrue(s.state.preamp <= -4.9)
        s.setTone("bass", 0.0)
        assertEquals(0.0, s.state.preamp)          // back to the base
        s.setPreamp(-2.0)
        assertFalse(s.autoClip)                    // a typed preamp turns the switch off
        val five = session(EqBand("PK", 1000.0, 5.0, 1.0))
        five.setAutoClip(true)
        assertEquals(-5.0, five.state.preamp)      // not -5.1
    }

    @Test
    fun theDevicesLimitsReachTheLayerAndFollowADeviceChange() {
        val s = session(own)
        s.setTone("bass", 6.0)
        s.setLimits(EqShapeDeviceLimits(shelves = false, maxBands = 10))
        assertTrue(s.state.layerResult.approximate)
        assertEquals("PK", s.state.outputBands.last().type)
        assertTrue("Approximate on this device" in layerNotes(s.state, layerFits(s.state)))
        s.setLimits(EqShapeDeviceLimits())
        assertEquals("LSC", s.state.outputBands.last().type)
        s.undo()                                    // a device change is not an undo step
        assertTrue(s.state.layer.isEmpty)
    }

    @Test
    fun undoKeepsTheLimitsInForce() {
        val s = session(own)
        s.setTone("bass", 6.0)
        s.setTone("bass", 7.0)
        val limits = EqShapeDeviceLimits(maxBoostDb = 3.0)
        s.setLimits(limits)
        s.undo()
        assertEquals(limits, s.state.limits)
        assertEquals(3.0, s.state.outputBands.last().gain)
    }

    @Test
    fun boostOverTwelveIsSaid() {
        val s = session()
        s.setShape("big_v"); s.setStrength(150.0); s.setTone("bass", 8.0)
        assertTrue("Boost limited to +12 dB" in layerNotes(s.state, layerFits(s.state)))
    }

    @Test
    fun aShapeOrSliderWithNoFreeBandIsRefusedAndSaid() {
        val s = session(*tenBands().toTypedArray())
        s.setLimits(EqShapeDeviceLimits(maxBands = 10))
        assertFalse(s.setShape("bass_lift"))
        assertFalse(s.setTone("bass", 2.0))
        assertTrue(s.state.layer.isEmpty)
        val fits = layerFits(s.state)
        assertEquals(setOf("flat"), fits.shapes)
        assertTrue(fits.tones.isEmpty())
        assertTrue("No free bands: remove 1" in layerNotes(s.state, fits))
    }

    @Test
    fun noRoomIsNotSaidWhileASliderStillWorks() {
        val s = session(*List(11) { EqBand("PK", 100.0 * (it + 1), 1.0, 1.0) }.toTypedArray())
        assertFalse(layerNotes(s.state, layerFits(s.state)).any { "No free bands" in it })
    }

    @Test
    fun aSmallerDeviceLaterDropsNothingAndSaysHowManyAreOver() {
        val s = session(*tenBands().toTypedArray())
        assertTrue(s.setShape("l"))
        val before = s.state.outputBands
        s.setLimits(EqShapeDeviceLimits(maxBands = 10))
        assertEquals(before.size, s.state.outputBands.size)
        assertEquals(2, s.state.core.bandsOver)
        // the chosen device's count blocks nothing and asks for nothing to be removed: the device side re-fits
        assertFalse(layerNotes(s.state, layerFits(s.state)).any { "too many" in it })
    }

    @Test
    fun moreBandsThanTheConnectedDeviceTakesIsOnlyAnInformationLine() {
        val bands = tenBands()
        assertEquals("The device takes 8 bands: it will be re-fitted, and you see the result first.", refitLine(bands, 8))
        assertNull(refitLine(bands, 10))
        assertNull(refitLine(bands, null))
        assertNull(refitLine(bands.map { it.copy(gain = 0.0) }, 5))
    }

    @Test
    fun overTheEditorsTwelveIsSaid() {
        val s = session(*tenBands().toTypedArray())
        s.setShape("l")
        s.addBand()
        s.edit(s.state.selected) { it.copy(gain = 1.0) }
        assertEquals("1 band too many: remove some", tooMany(1))
        assertTrue("1 band too many: remove some" in layerNotes(s.state, layerFits(s.state)))
    }

    @Test
    fun turnIntoBandsIsOneUndoStep() {
        val s = session(own)
        s.setShape("v")
        val heard = s.state.outputBands
        assertTrue(s.turnIntoBands())
        assertTrue(s.state.layer.isEmpty)
        assertEquals(heard, s.state.bands)
        s.undo()
        assertEquals("v", s.state.layer.shape)
        assertEquals(1, s.state.bands.size)
    }

    @Test
    fun resetAllAndClearAllClearTheLayerAndFlattenKeepsIt() {
        val s = session(own)
        s.setShape("v"); s.flatten()
        assertEquals("v", s.state.layer.shape)
        s.fullReset()
        assertTrue(s.state.layer.isEmpty)
        s.setShape("v"); s.resetAll()
        assertTrue(s.state.layer.isEmpty)
        s.setShape("v"); s.clearAll()
        assertTrue(s.state.layer.isEmpty)
        assertTrue(s.state.outputBands.isEmpty())
    }

    @Test
    fun theLayerAndTheSwitchAreSavedAndReadBack() {
        val s = session(own, preamp = -1.0)
        s.setAutoClip(true); s.setShape("warm"); s.setStrength(120.0); s.setTone("voices", -2.0)
        val back = eqStateFromJson(s.state.toJson())!!
        assertEquals(s.state.bands, back.bands)
        assertEquals(s.state.layer, back.layer)
        assertEquals(s.state.preamp, back.preamp)
        assertEquals(-1.0, back.clipBase)
    }

    @Test
    fun anOldSaveLoadsUnchanged() {
        val old = """{"preamp": -2.5, "bands": [{"type": "PK", "fc": 1000.0, "gain": 6.0, "q": 1.0, "enabled": true}], "warnings": []}"""
        val state = eqStateFromJson(old)!!
        assertEquals(-2.5, state.preamp)                 // the switch is off: nothing moves the preamp
        assertNull(state.clipBase)
        assertTrue(state.layer.isEmpty)
        assertEquals(EqBand("PK", 1000.0, 6.0, 1.0), state.bands.single())
    }

    @Test
    fun aDamagedLayerNeverLosesTheBands() {
        for (bad in listOf("\"x\"", "[1]", "{\"shape\": 4, \"strength\": \"NaN\", \"tones\": 3}", "null")) {
            val state = eqStateFromJson("""{"bands": [{"fc": 500.0}], "layer": $bad, "clipBase": "no"}""")!!
            assertEquals(500.0, state.bands.single().fc)
            assertEquals(EqLayer(), state.layer)
            assertNull(state.clipBase)
        }
    }

    @Test
    fun theSavedFileSurvivesARestart(@TempDir dir: File) {
        val file = File(dir, "manual-eq.json")
        val state = session(own).apply { setShape("v") }.state
        assertTrue(saveEqState(file, state))
        assertEquals(state.layer, loadEqState(file)!!.layer)
    }

    @Test
    fun anEqFromOutsideComesWithoutALayerAndSaysWhatWasLeftOut() {
        val doc = EqDocument(-3.0, listOf(EqBandDto("PK", 100.0, 2.0, 1.0, true), EqBandDto("LP", 9000.0, 0.0, 1.0, true)))
        val loaded = loadedState(doc)
        assertEquals(1, loaded.state.bands.size)
        assertEquals(1, loaded.notes.size)
        assertTrue(loaded.state.layer.isEmpty)
        assertEquals("Replaced your EQ. Pasted the EQ.", replacedMessage("Pasted the EQ."))
    }

    private fun matched(source: String, target: String) = EngineState(
        sides = mapOf("source" to SideState(true, short = source), "target" to SideState(true, short = target)),
    )

    @Test
    fun myFitKeepsTheNamesItWasFittedWith() {
        val names = FitNames()
        names.seen("iem", false, null, matched("A", "B"))
        assertTrue(names.names.isEmpty())
        names.seen("iem", true, null, matched("A", "B"))
        names.seen("iem", false, 1.5, matched("A", "B"))
        assertEquals("A → B", names.names["iem"])
        names.seen("iem", false, 1.5, matched("C", "D"))       // picked other sides on Match
        assertEquals("A → B", names.names["iem"])
        names.seen("iem", true, 1.5, matched("C", "D"))        // a fit that fails leaves the old name
        names.seen("iem", false, 1.5, matched("C", "D"))
        assertEquals("A → B", names.names["iem"])
        names.seen("iem", true, 1.5, matched("C", "D"))        // the state at the end is not what names it
        names.seen("iem", false, 2.5, matched("E", "F"))
        assertEquals("C → D", names.names["iem"])
        assertNull(names.names["headphone"])
    }

    @Test
    fun myFitIsNamedAndMissingWithoutAFit() {
        assertNull(fitName(null))
        assertEquals("A → Harman", fitName(EngineState(sides = mapOf("source" to SideState(true, short = "A")),
            settings = Settings(targetCurve = CurveRef("Harman")))))
        assertNull(fitStart("iem", false, "A → B"))
        val fit = fitStart("iem", true, "A → B")!!
        assertEquals("My fit: A → B", fitLabel(fit, both = false))
        assertEquals("My IEM fit: A → B", fitLabel(fit, both = true))
        assertEquals("IEM fit", fitStart("iem", true, null)!!.name)
    }

    @Test
    fun sliderValuesSnap() {
        assertEquals(1.5, snapTone(1.4f))
        assertEquals("0.0", snapTone(-0.1f).toString())
        assertEquals(105.0, snapStrength(106f))
        assertEquals("+2.5 dB", toneText(2.5))
    }

    @Test
    fun theThinLineShowsOnlyWhenItDiffers() {
        assertNull(differingCurve(floatArrayOf(1f, 2f), floatArrayOf(1f, 2.01f)))
        assertNotNull(differingCurve(floatArrayOf(1f, 2f), floatArrayOf(1f, 3f)))
    }
}
