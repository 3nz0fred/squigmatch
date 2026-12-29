package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Zero all gains, Clear all bands and the chosen device's limits. */
class EditorSmallGapsTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })

    private fun loaded(): SharedEqEditorViewModel {
        val vm = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)
        vm.loadDocument(EqDocument(-3.0, listOf(EqBandDto("LSC", 100.0, 6.0, 0.7, true), EqBandDto("PK", 3000.0, -4.0, 2.0, false))), "Mine")
        return vm
    }

    @Test fun oneUndoBringsEveryBandBackAfterZeroOrClear() {
        for (action in listOf<(SharedEqEditorViewModel) -> Unit>({ it.flatten() }, { it.clearAll() })) {
            val vm = loaded()
            val before = vm.ui.value.eq
            action(vm)
            assertTrue(vm.ui.value.eq.bands.all { it.gain == 0.0 })
            vm.undo()
            assertEquals(before.bands, vm.ui.value.eq.bands)
            assertEquals(before.preamp, vm.ui.value.eq.preamp)
        }
    }

    @Test fun theDevicesLimitsComeFromTheEnginesSettings() {
        val limits = shapeLimitsFor(Settings(
            limitBounds = mapOf("min" to listOf(20.0, 1000.0), "max" to listOf(2000.0, 16000.0), "boost" to listOf(1.0, 6.0),
                "cut" to listOf(-9.0, -1.0), "q" to listOf(1.0, 4.0)),
            bandCap = 5, locked = mapOf("shelves" to "Fake DAC"),
        ))
        assertEquals(EqShapeDeviceLimits(false, 20.0, 16000.0, 6.0, -9.0, EQ_Q_MIN, 4.0, 5), limits)
        assertEquals(EqShapeDeviceLimits(), shapeLimitsFor(Settings()), "nothing known yet, and never more bands than the editor holds")
    }

    @Test fun aDeviceChangeAltersNewShapesAndNeverTheBandsAlreadyThere() {
        val vm = loaded()
        val before = vm.ui.value
        vm.setDeviceLimits(EqShapeDeviceLimits(shelves = false, maxBoostDb = 2.0, maxCutDb = -2.0, maxBands = 1))
        assertEquals(before.eq.copy(limits = vm.ui.value.eq.limits), vm.ui.value.eq)
        assertEquals(before.canUndo, vm.ui.value.canUndo)
        vm.toggleShape("bass")
        vm.toggleShape("air")
        vm.setShapeAmount(8.0)
        val preview = vm.previewShapeBands()
        assertEquals(1, preview.size)
        assertTrue(preview.all { it.type == "PK" && it.gain <= 2.0 && it.gain >= -2.0 })
        vm.setDeviceLimits(EqShapeDeviceLimits())
        assertTrue(vm.previewShapeBands().size > 1, "and follow the next device")
    }

    @Test fun shapesStayInsideADeviceWhoseShelvesTakeLessThanItsPeaks() {
        // as the engine sends a CHU II DSP
        val settings = EngineJson.json.decodeFromString(Settings.serializer(), """{"band_cap":5,"shape_limits":{"shelves":true,
            "max_boost_db":12.0,"max_cut_db":-12.0,"min_q":0.1,"max_q":10.0,"shelf_max_boost_db":6.0,
            "shelf_max_cut_db":-6.0,"shelf_min_q":0.7,"shelf_max_q":1.0}}""")
        val limits = shapeLimitsFor(settings)
        for (shape in (EqShapes.library().rangeShapes + EqShapes.library().overallShapes).map { it.id }) {
            for (reverse in listOf(false, true)) for (b in EqShapes.buildBands(listOf(shape), 12.0, reverse, limits)) {
                if (b.type == "PK") assertTrue(b.gain in -12.0..12.0 && b.q in 0.1..10.0, "$shape $b")
                else assertTrue(b.gain in -6.0..6.0 && b.q in 0.7..1.0, "$shape $b")
            }
        }
        assertEquals(false, shapeLimitsFor(Settings(shapeLimits = settings.shapeLimits!!.copy(shelves = false))).shelves,
            "a chosen device with no shelves gets none, connected or not")
    }

    @Test fun aDeviceWithFewBandsSaysWhatItLeftOut() {
        val vm = loaded()
        vm.setDeviceLimits(EqShapeDeviceLimits(maxBands = 1))
        vm.toggleShape("bass")
        vm.toggleShape("air")
        assertEquals(2, vm.wantedShapeCount())
        vm.applyShapes()
        assertEquals("Left out Air (1 band): the device takes 1. Applied 1 shape band.", vm.ui.value.message)
        vm.setShapeStackOnTop(true)
        vm.applyShapes()
        assertTrue(vm.ui.value.message!!.endsWith("The EQ now has 2 bands; the device takes 1."), vm.ui.value.message)
        vm.applyPreset(EqShapes.library().presets.first { it.id == "fun_v" })
        assertTrue(vm.ui.value.message!!.startsWith("Left out "), vm.ui.value.message)
    }

    @Test fun clearingWithAvoidClippingOnTakesThePreampToZero() {
        val vm = loaded()
        vm.setPreamp(-6.0)
        vm.setAutoClip(true)
        vm.clearAll()
        assertEquals(0.0, vm.ui.value.eq.preamp)
        assertTrue(vm.ui.value.autoClip)
        vm.undo()
        assertEquals(-6.0, vm.ui.value.eq.preamp)
    }
}
