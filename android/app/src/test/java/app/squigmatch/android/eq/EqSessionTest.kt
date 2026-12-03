package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EqSessionTest {
    private fun session(vararg bands: EqBand, preamp: Double = 0.0) =
        EqSession(EqState(bands.toList(), preamp, if (bands.isEmpty()) -1 else 0))

    private val b1k = EqBand("PK", 1000.0, 4.0, 2.0)
    private val b100 = EqBand("LSC", 100.0, -3.0, 0.7)

    // ---- add / remove memory

    @Test
    fun brandNewBandGoesInMiddleOfWidestGap() {
        val s = session()
        assertEquals(AddResult.Added, s.addBand())
        assertEquals(1000.0, s.state.bands[0].fc, 1e-6)
        // 1 kHz alone: the widest gap is 1 kHz..20 kHz (1.30 decades) vs 20..1000 (1.70 decades)
        assertEquals(AddResult.Added, s.addBand())
        assertEquals(Math.sqrt(20.0 * 1000.0), s.state.bands[1].fc, 1e-6)
        assertEquals(0.0, s.state.bands[1].gain, 0.0)
        assertEquals(1.0, s.state.bands[1].q, 0.0)
        assertEquals("PK", s.state.bands[1].type)
    }

    @Test
    fun removedBandComesBackWithItsValues() {
        val s = session(b100, b1k)
        s.remove(1)
        assertEquals(1, s.state.bands.size)
        assertEquals(AddResult.BroughtBack, s.addBand())
        assertEquals(b1k, s.state.bands.last())
        assertEquals(0, s.removedCount)
    }

    @Test
    fun mostRecentlyRemovedFirst() {
        val s = session(b100, b1k, EqBand("PK", 8000.0, 2.0, 1.0))
        s.remove(0)   // 100
        s.remove(1)   // 8000 (list is now 1k, 8000)
        s.addBand()
        assertEquals(8000.0, s.state.bands.last().fc, 0.0)
        s.addBand()
        assertEquals(100.0, s.state.bands.last().fc, 0.0)
    }

    @Test
    fun removedBandTooCloseToAnExistingOneIsSkipped() {
        val s = session(b100, b1k)
        s.remove(0)                               // remembers 100 Hz
        s.edit(0) { it.copy(fc = 105.0) }          // 105 Hz is within 1/6 octave of 100 Hz
        assertEquals(AddResult.Added, s.addBand())
        assertEquals(1, s.removedCount)            // still remembered
        assertTrue(s.state.bands.none { it.fc == 100.0 })
    }

    @Test
    fun skipsToOlderRemovedBand() {
        val s = session(b100, b1k, EqBand("PK", 8000.0, 2.0, 1.0))
        s.remove(2)    // 8000, remembered first
        s.remove(0)    // 100, remembered second (newest)
        s.edit(0) { it.copy(fc = 102.0) }   // 1k band moved next to 100 Hz
        s.addBand()
        assertEquals(8000.0, s.state.bands.last().fc, 0.0)
        assertEquals(1, s.removedCount)
    }

    @Test
    fun addAndRemoveAreOneUndoStepEach() {
        val s = session(b1k)
        s.addBand()
        assertEquals(2, s.state.bands.size)
        s.remove(1)
        assertEquals(1, s.state.bands.size)
        s.addBand()
        s.undo()
        assertEquals(1, s.state.bands.size)
        s.undo()
        assertEquals(2, s.state.bands.size)
        s.undo()
        assertEquals(1, s.state.bands.size)
        assertFalse(s.canUndo)
    }

    @Test
    fun fullEqRefusesToAdd() {
        val s = EqSession(EqState((1..MAX_BANDS).map { EqBand(fc = 100.0 * it) }))
        assertEquals(AddResult.Full, s.addBand())
        assertEquals(MAX_BANDS, s.state.bands.size)
    }

    @Test
    fun rememberedBandKeepsBypass() {
        val s = session(b1k.copy(enabled = false), b100)
        s.remove(0)
        s.addBand()
        assertFalse(s.state.bands.last().enabled)
    }

    // ---- restore

    @Test
    fun restoreGoesBackToLoadedAndIsOneUndoStep() {
        val s = session(b100, b1k)
        s.load(EqState(listOf(b1k), 0.0, 0))
        assertFalse(s.canRestore)
        s.edit(0) { it.copy(gain = 9.0) }
        s.addBand()
        assertTrue(s.canRestore)
        s.restore()
        assertEquals(listOf(b1k), s.state.bands)
        assertFalse(s.canRestore)
        s.undo()
        assertEquals(2, s.state.bands.size)
        assertEquals(9.0, s.state.bands[0].gain, 0.0)
    }

    @Test
    fun restoreDoesNothingWhenEqual() {
        val s = session(b1k)
        s.restore()
        assertFalse(s.canUndo)
    }

    @Test
    fun loadIsUndoableAndBecomesTheBaseline() {
        val s = session(b1k)
        s.load(EqState(listOf(b100), -2.0, 0))
        assertFalse(s.canRestore)
        s.undo()
        assertEquals(listOf(b1k), s.state.bands)
        assertTrue(s.canRestore)   // differs from the (second) loaded one
    }

    // ---- reset

    @Test
    fun resetAllFlattensGainQAndPreampKeepingFcAndType() {
        val s = session(b100, b1k.copy(enabled = false), preamp = -5.0)
        s.resetAll()
        assertTrue(s.state.isFlat)
        assertEquals(0.0, s.state.preamp, 0.0)
        assertEquals(listOf("LSC", "PK"), s.state.bands.map { it.type })
        assertEquals(listOf(100.0, 1000.0), s.state.bands.map { it.fc })
        assertFalse(s.state.bands[1].enabled)
        s.undo()
        assertEquals(-5.0, s.state.preamp, 0.0)
        assertEquals(-3.0, s.state.bands[0].gain, 0.0)
    }

    @Test
    fun resetBandIsOneStepAndOnlyThatBand() {
        val s = session(b100, b1k)
        assertFalse(s.state.bandIsFlat(1))
        s.resetBand(1)
        assertTrue(s.state.bandIsFlat(1))
        assertFalse(s.state.bandIsFlat(0))
        assertEquals(1000.0, s.state.bands[1].fc, 0.0)
        s.undo()
        assertEquals(4.0, s.state.bands[1].gain, 0.0)
        assertEquals(2.0, s.state.bands[1].q, 0.0)
    }

    // ---- drags are one step

    @Test
    fun aDragIsOneUndoStep() {
        val s = session(b1k)
        s.beginEdit()
        for (g in 5..40) s.edit(0) { it.copy(gain = g * 0.5) }
        s.endEdit()
        s.undo()
        assertEquals(4.0, s.state.bands[0].gain, 0.0)
        assertFalse(s.canUndo)
        s.redo()
        assertEquals(20.0, s.state.bands[0].gain, 0.0)
    }

    @Test
    fun aDragThatChangesNothingLeavesNoStep() {
        val s = session(b1k)
        s.beginEdit()
        s.endEdit()
        assertFalse(s.canUndo)
        assertNull(s.nextRemoved())
    }
}
