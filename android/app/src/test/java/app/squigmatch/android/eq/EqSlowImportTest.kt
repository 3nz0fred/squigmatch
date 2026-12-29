package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** An import the engine takes a while over (a Wavelet curve is fitted) never lands on something newer. */
class EqSlowImportTest {
    private val own = EqBand("PK", 1000.0, 4.0, 2.0)
    private val session = EqSession(EqState(listOf(own), 0.0, 0))

    @Test
    fun theLatestImportWins() {
        val first = session.startImport()
        val second = session.startImport()
        assertEquals(LateImport.Superseded, session.check(first))
        assertEquals(LateImport.Fine, session.check(second))
    }

    @Test
    fun anEditOrADragSinceItBeganKeepsTheEditorAsItIs() {
        val edited = session.startImport()
        session.edit(0) { it.copy(gain = 1.0) }
        assertEquals(LateImport.Edited, session.check(edited))
        val dragged = session.startImport()
        session.beginEdit()
        assertEquals(LateImport.Edited, session.check(dragged))
    }

    @Test
    fun anyLoadSinceItBeganSupersedesIt() {
        val t = session.startImport()
        session.load(EqState(listOf(own), 0.0, 0))
        assertEquals(LateImport.Superseded, session.check(t))
    }

    @Test
    fun pickingABandDoesNotStopIt() {
        val t = session.startImport()
        session.select(-1)
        assertEquals(LateImport.Fine, session.check(t))
    }
}
