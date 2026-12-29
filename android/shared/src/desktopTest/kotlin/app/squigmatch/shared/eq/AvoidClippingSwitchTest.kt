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

/** The "Avoid clipping" switch: the preamp follows the curve until it is typed over. */
class AvoidClippingSwitchTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })
    private val store = inMemoryPlatformServices().settings.open("eq_editor")

    private fun editor() = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, store = store)

    @Test fun thePreampFollowsThePeakAndALoadedEqIsNotMarkedEdited() {
        val vm = editor()
        vm.setAutoClip(true)
        vm.loadDocument(EqDocument(0.0, listOf(EqBandDto("PK", 1000.0, 4.0, 1.0, true))), "Boost")
        assertEquals(-4.0, vm.ui.value.eq.preamp, 0.11)
        assertFalse("edited" in vm.ui.value.subtitle)
        vm.edit(0) { it.copy(gain = 6.0) }
        assertEquals(-6.0, vm.ui.value.eq.preamp, 0.11)
        assertTrue(editor().ui.value.autoClip, "kept for the next run")
        vm.setPreamp(-1.0)
        assertFalse(vm.ui.value.autoClip)
        assertEquals(-1.0, vm.ui.value.eq.preamp)
    }

    @Test fun resettingFlatBandsAgainAddsNoUndoStep() {
        val vm = loaded(-4.0, 3.0)
        vm.setAutoClip(true)
        vm.resetAll()
        vm.undo()
        vm.redo()
        vm.resetAll()
        vm.undo()
        assertEquals(3.0, vm.ui.value.eq.bands.single().gain, "one Undo takes back the one real reset")
        vm.resetAll()
        vm.undo()
        vm.redo()
        assertEquals(0.0, vm.ui.value.eq.bands.single().gain)
        vm.undo()
        vm.resetAll()
        assertEquals(0.0, vm.ui.value.eq.bands.single().gain)
    }

    @Test fun aSecondResetKeepsRedo() {
        val vm = loaded(-4.0, 3.0)
        vm.setAutoClip(true)
        vm.resetAll()
        vm.addBand()
        vm.undo()
        vm.resetAll()
        assertTrue(vm.ui.value.canRedo)
    }

    @Test fun anOldSavedStateOpensAlreadyObeyingTheSwitch() {
        store.putString("state", """{"title":"Old","eq":{"preamp":9.9,"bands":[{"type":"PK","fc":1000,"gain":-4,"q":1,"on":true}]},"autoClip":true}""")
        val vm = editor()
        assertTrue(vm.ui.value.autoClip)
        assertEquals(0.0, vm.ui.value.eq.preamp)
        vm.edit(0) { it.copy(gain = -5.0) }
        vm.restore()
        assertEquals(0.0, vm.ui.value.eq.preamp)
    }

    private fun peak(gain: Double) = listOf(EqBandDto("PK", 1000.0, gain, 1.0, true))
    private fun loaded(preamp: Double, gain: Double) = editor().also {
        it.setAutoClip(false)
        it.loadDocument(EqDocument(preamp, peak(gain)), "Loaded")
    }

    @Test fun aLoadedPreampThatIsAlreadyLowEnoughIsLeftAlone() {
        val vm = loaded(-9.0, 4.0)
        vm.setAutoClip(true)
        assertEquals(-9.0, vm.ui.value.eq.preamp)
        assertFalse(vm.ui.value.canRestore)
    }

    @Test fun cutsOnlyNeverRaiseThePreamp() {
        val vm = loaded(-3.0, -4.0)
        vm.setAutoClip(true)
        assertEquals(-3.0, vm.ui.value.eq.preamp)
        vm.avoidClipping()
        assertEquals(-3.0, vm.ui.value.eq.preamp, "the phone's one-off button never raises it either")
    }

    @Test fun switchingOnIsOneUndoStepAndRestoreKeepsTheSwitchOn() {
        val vm = loaded(0.0, 4.0)
        vm.setAutoClip(true)
        assertEquals(-4.0, vm.ui.value.eq.preamp, 0.11)
        assertFalse(vm.ui.value.canRestore, "the switch stays, so there is nothing to bring back")
        assertFalse("edited" in vm.ui.value.subtitle, "a preamp that follows the peak is not an edit")
        vm.undo()
        assertEquals(0.0, vm.ui.value.eq.preamp)
        assertFalse(vm.ui.value.autoClip, "one step: the switch and the preamp go together")
        assertEquals(1, vm.ui.value.eq.bands.size)
        vm.redo()
        assertTrue(vm.ui.value.autoClip)
        vm.edit(0) { it.copy(gain = 8.0) }
        vm.restore()
        assertTrue(vm.ui.value.autoClip)
        assertEquals(-4.0, vm.ui.value.eq.preamp, 0.11)
        assertFalse(vm.ui.value.canRestore)
    }

    @Test fun itFollowsEditsButNeverAboveTheLoadedPreamp() {
        val vm = loaded(-2.0, 1.0)
        vm.setAutoClip(true)
        vm.edit(0) { it.copy(gain = 6.0) }
        assertEquals(-6.0, vm.ui.value.eq.preamp, 0.11)
        vm.edit(0) { it.copy(gain = -6.0) }
        assertEquals(-2.0, vm.ui.value.eq.preamp)
        vm.resetAll()
        assertEquals(-2.0, vm.ui.value.eq.preamp, "flat bands are not made louder by the switch")
    }

    @Test fun anEqLoadedWhileItIsOnKeepsItsOwnPreampAsTheCeiling() {
        val vm = editor()
        vm.setAutoClip(true)
        vm.loadDocument(EqDocument(-9.0, peak(4.0)), "Quiet")
        assertEquals(-9.0, vm.ui.value.eq.preamp)
        vm.edit(0) { it.copy(gain = -4.0) }
        assertEquals(-9.0, vm.ui.value.eq.preamp)
        assertEquals(-9.0, editor().also { it.edit(0) { b -> b.copy(gain = -5.0) } }.ui.value.eq.preamp, "kept for the next run")
    }
}
