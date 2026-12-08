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

    // ---- add / remove

    @Test
    fun addBandFillsTheSetPointsFirstToLast() {
        val s = session()
        for (sp in SET_POINTS) assertEquals(AddResult.Added, s.addBand())
        assertEquals(SET_POINTS, s.state.bands.map { it.fc })
        assertEquals(AddResult.Full, s.addBand())
        s.undo()
        s.removeLast()
        assertEquals(SET_POINTS.take(10), s.state.bands.map { it.fc })
        assertEquals(0.0, EqSession().also { it.addBand() }.state.bands[0].gain, 0.0)
        assertEquals(Math.sqrt(2.0), EqSession().also { it.addBand() }.state.bands[0].q, 1e-9)
        assertEquals("PK", EqSession().also { it.addBand() }.state.bands[0].type)
    }

    @Test
    fun addedBandIsSortedInAndSelected() {
        val s = session(EqBand("PK", 100.0, 1.0, 1.0), EqBand("PK", 3000.0, 2.0, 1.0), EqBand("PK", 500.0, 3.0, 1.0))
        s.addBand()                                   // 20 Hz: before the first higher band
        assertEquals(listOf(20.0, 100.0, 3000.0, 500.0), s.state.bands.map { it.fc })
        assertEquals(0, s.state.selected)
        s.addBand()                                   // 32 Hz
        assertEquals(listOf(20.0, 32.0, 100.0, 3000.0, 500.0), s.state.bands.map { it.fc })
        assertEquals(1, s.state.selected)
    }

    @Test
    fun nextSetPointRules() {
        assertEquals(20.0, nextSetPoint(emptyList()))
        assertEquals(63.0, nextSetPoint(listOf(20.0, 32.0)))
        assertEquals(125.0, nextSetPoint(listOf(66.0, 20.0, 32.0)))   // 66 Hz occupies 63
        assertEquals(20.0, nextSetPoint(listOf(32.0, 63.0)))          // a hole is refilled
        assertNull(nextSetPoint(SET_POINTS))
        assertNull(nextSetPoint(SET_POINTS.map { it * 1.05 }))
    }

    @Test
    fun removeLastTakesTheHighestNumberedBandAndIsOneUndoStep() {
        val s = session(b100, b1k)
        assertTrue(s.removeLast())
        assertEquals(listOf(b100), s.state.bands)
        s.undo()
        assertEquals(listOf(b100, b1k), s.state.bands)
        assertTrue(s.removeLast()); assertTrue(s.removeLast())
        assertFalse(s.removeLast())
        assertTrue(s.state.bands.isEmpty())
    }

    @Test
    fun addAfterAnExplicitRemoveRefillsTheHole() {
        val s = session()
        repeat(4) { s.addBand() }                     // 20 32 63 125
        s.remove(1)
        assertEquals(listOf(20.0, 63.0, 125.0), s.state.bands.map { it.fc })
        s.addBand()
        assertEquals(listOf(20.0, 32.0, 63.0, 125.0), s.state.bands.map { it.fc })
        assertEquals(1, s.state.selected)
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
        assertEquals(9.0, s.state.bands[1].gain, 0.0)   // the added 20 Hz band sorts in first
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
    }
}
