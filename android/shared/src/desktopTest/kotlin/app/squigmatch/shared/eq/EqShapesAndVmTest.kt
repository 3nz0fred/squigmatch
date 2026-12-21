package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EqShapesAndVmTest {
    private val noopBridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    }

    @Test fun shapesMatchPythonRecipesAndRespectReverseAndNoShelfDevice() {
        val lib = EqShapes.library()
        assertTrue(lib.rangeShapes.size >= 6)
        assertTrue(lib.overallShapes.size >= 6)
        assertTrue(lib.presets.size >= 6)

        val fwd = EqShapes.buildBands(listOf("bass", "air"), amount = 6.0, reverse = false)
        val rev = EqShapes.buildBands(listOf("bass", "air"), amount = 6.0, reverse = true)
        assertEquals(2, fwd.size)
        assertEquals("LSC", fwd[0].type)
        assertEquals(6.0, fwd[0].gain, 1e-4)
        assertEquals(-6.0, rev[0].gain, 1e-4)
        assertEquals("HSC", fwd[1].type)
        assertEquals(-6.0, rev[1].gain, 1e-4)

        val pkOnly = EqShapes.buildBands(
            listOf("bass", "treble"),
            amount = 8.0,
            limits = EqShapeDeviceLimits(shelves = false, maxBoostDb = 6.0),
        )
        assertTrue(pkOnly.all { it.type == "PK" && it.gain <= 6.0 })
    }

    @Test fun editorViewModelAppliesShapesStackingAndUndo() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = SharedEqEditorViewModel(Engine(noopBridge), scope, Dispatchers.Unconfined, SharedEqState())
        try {
            vm.toggleShape("bass")
            vm.setShapeAmount(5.0)
            vm.applyShapes()
            assertEquals(1, vm.ui.value.eq.bands.size)
            assertEquals(5.0, vm.ui.value.eq.bands[0].gain, 1e-4)

            // Stack air on top
            vm.setShapeStackOnTop(true)
            vm.toggleShape("bass")
            vm.toggleShape("air")
            vm.applyShapes()
            assertEquals(2, vm.ui.value.eq.bands.size)

            vm.undo()
            assertEquals(1, vm.ui.value.eq.bands.size)
            vm.redo()
            assertEquals(2, vm.ui.value.eq.bands.size)

            val preset = EqShapes.library().presets.first { it.id == "fun_v" }
            vm.applyPreset(preset)
            assertEquals("Fun V", vm.ui.value.title)
            assertEquals(3, vm.ui.value.eq.bands.size)
        } finally { scope.cancel() }
    }
}
