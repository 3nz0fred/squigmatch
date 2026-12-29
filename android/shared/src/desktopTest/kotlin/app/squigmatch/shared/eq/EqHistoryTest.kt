package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.platform.inMemoryPlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Undo, Redo, Restore and the sliders' room, in the editor's view model. */
class EqHistoryTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })
    private fun editor() = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)
    private fun doc(n: Int, gain: Double = 2.0, preamp: Double = -4.0) =
        EqDocument(preamp, List(n) { EqBandDto("PK", 100.0 * (it + 1), gain, 1.0, true) })
    private fun SharedEqEditorViewModel.eq() = ui.value.eq

    @Test fun afterReopeningRestoreStillKnowsTheRealCeiling() {
        val store = inMemoryPlatformServices().settings.open("eq_editor")
        fun open() = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, store = store)
        val first = open()
        first.loadDocument(doc(3, gain = 0.0, preamp = 0.0), "Flat"); first.chooseShape("bass_lift")
        assertTrue(first.ui.value.autoClip && first.eq().preamp < 0.0)

        val again = open()
        assertFalse(again.ui.value.canRestore)
        again.setDeviceLimits(EqShapeDeviceLimits(shelves = false))
        assertFalse(again.ui.value.canRestore, "a device is not a change to the EQ")
        again.setDeviceLimits(EqShapeDeviceLimits())
        again.edit(0) { it.copy(gain = 6.0) }
        again.restore()
        assertFalse(again.ui.value.canRestore)
        again.chooseShape("flat")
        assertEquals(0.0, again.eq().preamp, "with the boost gone the EQ is as loud as it was")
    }

    @Test fun theNameGoesWithUndoRedoAndRestore() {
        val vm = editor()
        vm.loadDocument(doc(3), "Mine"); vm.loadDocument(doc(5), "Theirs")
        vm.undo(); assertEquals("Mine" to 3, vm.ui.value.title to vm.eq().bands.size)
        vm.redo(); assertEquals("Theirs" to 5, vm.ui.value.title to vm.eq().bands.size)
        vm.undo(); vm.restore()
        assertEquals("Theirs" to 5, vm.ui.value.title to vm.eq().bands.size, "Restore is what was started from last")
        val other = editor()
        other.loadDocument(doc(3), "Mine"); other.loadDocument(doc(5), "Theirs"); other.chooseShape("v")
        other.undo(); other.undo()
        assertEquals("Mine" to 3, other.ui.value.title to other.eq().bands.size)
        other.clearAll(); assertEquals("Mine", other.ui.value.title)
    }

    @Test fun aPressThatChangesNothingKeepsRedo() {
        val vm = editor()
        vm.setTone("bass", 4.0); vm.setTone("treble", 2.0); vm.undo()
        vm.beginEdit(); assertTrue(vm.ui.value.canRedo); vm.setTone("bass", 4.0); vm.endEdit()
        assertTrue(vm.ui.value.canRedo)
        vm.beginEdit(); vm.setTone("bass", 5.0); vm.endEdit()
        assertFalse(vm.ui.value.canRedo, "a change does clear it")
    }

    @Test fun aToneSliderStaysAliveThroughZeroInItsOwnDrag() {
        val vm = editor()
        vm.loadDocument(doc(3), "Mine"); vm.setTone("bass", 6.0)
        vm.setDeviceLimits(EqShapeDeviceLimits(maxBands = 3))   // the tone's bands are already over it
        vm.beginEdit()
        vm.setTone("bass", 0.0)
        assertTrue("bass" in vm.ui.value.heldTones)
        vm.setTone("bass", 3.0)
        assertEquals(3.0, vm.eq().layer.tone("bass"))
        vm.setTone("treble", 3.0)
        assertEquals(0.0, vm.eq().layer.tone("treble"), "one that had no bands stays blocked")
        vm.setTone("bass", 0.0); vm.endEdit()
        assertTrue(vm.ui.value.heldTones.isEmpty())
        vm.setTone("bass", 3.0)
        assertEquals(0.0, vm.eq().layer.tone("bass"), "after the drag it needs room again")
    }

    @Test fun restoreKeepsTheAvoidClippingSwitchAndThenHasNothingToDo() {
        val vm = editor()
        vm.loadDocument(doc(3, preamp = -9.0), "Mine")   // switch off, loaded preamp -9
        vm.setAutoClip(true)
        vm.edit(0) { it.copy(gain = 12.0) }
        vm.restore()
        assertTrue(vm.ui.value.autoClip)
        assertEquals(-9.0, vm.eq().preamp, "the loaded preamp is the ceiling")
        assertFalse(vm.ui.value.canRestore)
        vm.edit(0) { it.copy(gain = 20.0) }
        assertTrue(vm.eq().preamp < -9.0, "and it still follows the peak")

        val high = editor()
        high.loadDocument(doc(1, gain = 6.0, preamp = 0.0), "Mine"); high.setAutoClip(true); high.edit(0) { it.copy(gain = 1.0) }
        high.restore()
        assertTrue(high.ui.value.autoClip)
        assertEquals(high.eq().safePreamp(0.0), high.eq().preamp)
        assertFalse(high.ui.value.canRestore)

        val off = editor()
        off.setAutoClip(false)
        off.loadDocument(doc(3, preamp = -9.0), "Mine"); off.edit(0) { it.copy(gain = 12.0) }; off.restore()
        assertFalse(off.ui.value.autoClip)
        assertEquals(-9.0, off.eq().preamp)
        assertFalse(off.ui.value.canRestore)
    }
}
