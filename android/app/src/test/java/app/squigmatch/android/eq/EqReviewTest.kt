package app.squigmatch.android.eq

import app.squigmatch.android.device.sourceToOffer
import app.squigmatch.shared.eq.EqLayer
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import app.squigmatch.shared.match.WriteSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EqReviewTest {
    private val own = EqBand("PK", 1000.0, 4.0, 2.0)
    private fun session(vararg bands: EqBand, preamp: Double = 0.0) =
        EqSession(EqState(bands.toList(), preamp, if (bands.isEmpty()) -1 else 0))

    // ---- what the Device tab offers

    @Test
    fun aFlatEditorDoesNotComeBeforeAFit() {
        val all = listOf(WriteSource.EditorEq, WriteSource.IemFit, WriteSource.Clipboard)
        val flat = eqBlankEqState()
        assertEquals(WriteSource.IemFit, sourceToOffer(null, all, flat.soundsFlat))
        assertEquals(WriteSource.EditorEq, sourceToOffer(WriteSource.EditorEq, all, flat.soundsFlat))     // Send, or chosen
        assertEquals(WriteSource.EditorEq, sourceToOffer(null, listOf(WriteSource.EditorEq), flat.soundsFlat))
        assertEquals(WriteSource.EditorEq, sourceToOffer(null, all, EqState(listOf(own)).soundsFlat))
        assertEquals(WriteSource.EditorEq, sourceToOffer(null, all, flat.copy(layer = EqLayer(shape = "v")).soundsFlat))
        assertEquals(WriteSource.IemFit, sourceToOffer(null, all, EqState(listOf(own.copy(enabled = false))).soundsFlat))
    }

    @Test
    fun aShapeAtNoStrengthIsFlat() {
        val flat = eqBlankEqState()
        assertTrue(flat.copy(layer = EqLayer(shape = "v", strength = 0.0)).soundsFlat)
    }

    // ---- the clipping warning

    @Test
    fun theWarningUsesThePeakOfNowWhileAvoidClippingIsOn() {
        val s = session(own.copy(gain = 0.0))
        s.setAutoClip(true)
        s.beginEdit()
        s.edit(0) { it.copy(gain = 9.0) }
        assertEquals(0.0, clipOver(s.state, drawnPeak = 0.0), 1e-9)
        s.setAutoClip(false)
        s.setPreamp(0.0)
        assertEquals(9.0, clipOver(s.state, drawnPeak = 9.0), 1e-9)
    }

    // ---- a tone slider during its drag

    @Test
    fun aToneSliderDraggedThroughZeroKeepsMoving() {
        val s = session(own)
        assertTrue(s.setTone("bass", 3.0))
        s.setLimits(EqShapeDeviceLimits(maxBands = 1))
        s.beginEdit()
        assertTrue(s.setTone("bass", 0.0))
        assertTrue(s.setTone("bass", -2.0))
        s.endEdit()
        assertTrue(s.setTone("bass", 0.0))
        assertFalse(s.setTone("bass", 2.0))        // the drag is over: no room for it
    }

    // ---- Restore and the Avoid clipping switch

    @Test
    fun restoreKeepsTheSwitchOnWithTheLoadedPreampAsCeiling() {
        val s = session(own)
        s.load(EqState(listOf(own.copy(gain = 1.0)), -2.0, 0), clip = false)
        s.setAutoClip(true)
        s.edit(0) { it.copy(gain = 9.0) }
        s.restore()
        assertTrue(s.autoClip)
        assertEquals(-2.0, s.state.clipBase)
        assertEquals(-2.0, s.state.preamp)
        assertFalse(s.canRestore)
    }

    @Test
    fun restoreWithTheSwitchOnFollowsThePeak() {
        val s = session(own)
        s.load(EqState(listOf(own), 0.0, 0), clip = false)
        s.setAutoClip(true)                        // the restored preamp is no longer the loaded 0 dB
        s.edit(0) { it.copy(gain = 1.0) }
        s.restore()
        assertEquals(-4.0, s.state.preamp, 0.11)
        assertTrue(s.autoClip)
        assertFalse(s.canRestore)
    }

    @Test
    fun restoreWithTheSwitchOffBringsTheLoadedPreampBack() {
        val s = session(own)
        s.load(EqState(listOf(own), -1.0, 0), clip = true)
        s.setPreamp(-7.0)
        assertFalse(s.autoClip)
        s.restore()
        assertFalse(s.autoClip)
        assertEquals(-1.0, s.state.preamp)
        assertFalse(s.canRestore)
    }

    @Test
    fun theCeilingSurvivesAReopenedApp() {
        val boost = own.copy(gain = 10.5)
        val s = EqSession(EqState(listOf(boost), -10.6, 0, clipBase = 0.0).followingPeak())
        s.edit(0) { it.copy(gain = 3.0) }
        s.restore()
        assertEquals(0.0, s.state.clipBase)
        assertFalse(s.canRestore)
        s.edit(0) { it.copy(gain = 0.0) }
        assertEquals(0.0, s.state.preamp, 1e-9)
    }

    @Test
    fun anotherDeviceAloneDoesNotOfferRestore() {
        val saved = EqState(listOf(own), 0.0, 0, clipBase = 0.0, layer = EqLayer(shape = "v", strength = 150.0)).followingPeak()
        val started = EqSession(saved)
        val loaded = session(own)
        loaded.load(saved.copy(preamp = 0.0, clipBase = null), clip = true)
        for (s in listOf(started, loaded)) {
            for (limits in listOf(EqShapeDeviceLimits(maxBands = 2), EqShapeDeviceLimits(shelves = false), EqShapeDeviceLimits(maxBoostDb = 1.0, maxCutDb = -1.0), EqShapeDeviceLimits())) {
                s.setLimits(limits)
                assertFalse(s.canRestore, "$limits")
            }
        }
    }

    @Test
    fun restoreIsNotOfferedJustAfterTheAppStarts() {
        val saved = EqState(listOf(own.copy(gain = 6.0)), -6.0, 0, clipBase = 0.0)
        assertFalse(EqSession(saved).canRestore)
    }
}
