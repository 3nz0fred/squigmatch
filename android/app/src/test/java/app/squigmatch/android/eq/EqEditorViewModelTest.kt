package app.squigmatch.android.eq

import android.app.Application
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.SideState
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.CleanupMode
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The view model's own logic, on the JVM: only the files folder of the Application is needed. What calls the engine
 * (paste, file, My fit, export, a save that is not refused) can't run here: there is no Python.
 */
class EqEditorViewModelTest {
    // the view model saves a moment after a change, so the folder is left for the system to clear
    @TempDir(cleanup = CleanupMode.NEVER) lateinit var dir: File

    private class FilesApp(private val files: File) : Application() {
        override fun getFilesDir(): File = files
    }

    private fun model() = EqEditorViewModel(FilesApp(dir), CoroutineScope(Dispatchers.Unconfined))
    private fun doc(n: Int) = EqDocument(-1.0, List(n) { EqBandDto("PK", 100.0 * (it + 1), 2.0, 1.0, true) })

    @Test
    fun aNewEditorIsBlankWithAvoidClippingOn() {
        val eq = model().ui.value.eq
        assertEquals(eqBlankEqState().bands, eq.bands)
        assertEquals(0.0, eq.clipBase)
    }

    @Test
    fun startingFromSaysReplacedWithUndo() {
        val vm = model()
        vm.chooseShape("v")
        vm.loadPreset(doc(2), "Mine")
        assertEquals("Replaced your EQ. Opened Mine.", vm.ui.value.message)
        assertTrue(vm.ui.value.messageUndo)
        assertTrue(vm.ui.value.eq.layer.isEmpty)
        vm.undo()
        assertEquals("v", vm.ui.value.eq.layer.shape)
        vm.startBlank()
        assertEquals("Replaced your EQ. Five flat bands.", vm.ui.value.message)
        assertEquals(0.0, vm.ui.value.eq.clipBase)
        vm.consumeMessage()
        vm.startBlank()                                  // nothing changed: nothing to undo
        assertFalse(vm.ui.value.messageUndo)
    }

    @Test
    fun restoreLeavesAvoidClippingOn() {
        val vm = model()
        vm.loadPreset(doc(2), "Mine")
        vm.chooseShape("v")
        vm.restore()
        assertEquals("Restored the EQ as it was when you loaded it. Undo brings your edits back.", vm.ui.value.message)
        assertEquals(-1.0, vm.ui.value.eq.clipBase)
        assertFalse(vm.ui.value.canRestore)
    }

    @Test
    fun aSliderDragIsOneUndoStep() {
        val vm = model()
        vm.beginEdit(); vm.setTone("bass", 1.0); vm.setTone("bass", 3.0)
        assertTrue(vm.ui.value.dragging)
        vm.endEdit()
        vm.undo()
        assertTrue(vm.ui.value.eq.layer.isEmpty)
        assertFalse(vm.ui.value.canUndo)
    }

    @Test
    fun noFreeBandIsSaid() {
        val vm = model()
        vm.loadPreset(doc(12), "Full")
        vm.chooseShape("bass_lift")
        assertEquals(NO_FREE_BANDS, vm.ui.value.message)
        vm.consumeMessage()
        vm.setTone("bass", 2.0)
        assertEquals(NO_FREE_BANDS, vm.ui.value.message)
        assertTrue(vm.ui.value.eq.layer.isEmpty)
    }

    @Test
    fun aPresetOfMoreThanTwelveBandsIsNotSaved() {
        val vm = model()
        vm.loadPreset(doc(11), "Eleven")
        vm.chooseShape("bass_lift")
        vm.addBand()
        vm.edit(vm.ui.value.eq.selected) { it.copy(gain = 1.0) }
        vm.consumeMessage()
        vm.saveAsPreset("x", "")
        assertEquals("1 band too many: remove some", vm.ui.value.message)
    }

    @Test
    fun theDevicesLimitsReachTheLayer() {
        val vm = model()
        vm.setTone("bass", 6.0)
        vm.setDeviceLimits(EqShapeDeviceLimits(shelves = false))
        assertTrue(vm.ui.value.eq.layerResult.approximate)
    }

    @Test
    fun aFitIsNamedWhenItIsMade() {
        val vm = model()
        val state = EngineState(sides = mapOf("source" to SideState(true, short = "A")))
        vm.onFit("iem", true, null, state)
        vm.onFit("iem", false, 1.0, state)
        assertEquals("A", vm.ui.value.fitNames["iem"])
    }

    @Test
    fun theLayerComesBackAfterTheAppIsClosed() {
        val vm = model()
        vm.chooseShape("warm")
        val file = File(dir, "manual-eq.json")
        val until = System.currentTimeMillis() + 5000
        while (loadEqState(file)?.layer?.shape != "warm" && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("warm", model().ui.value.eq.layer.shape)
    }
}
