package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.platform.inMemoryPlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** "Start from" in the editor's view model: what it replaces, and how it is taken back. */
class EqStartFromTest {
    private val fit = EqDocument(-4.0, listOf(EqBandDto("PK", 100.0, 4.0, 1.0, true), EqBandDto("PK", 3000.0, -2.0, 2.0, true)))
    private val exported = mutableListOf<String>()
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "eq_from_text", "eq_from_fit" -> Engine.json.encodeToString(EqDocument.serializer(), fit)
            "eq_export" -> { exported += args[0] as String; """{"name":"eq.txt","text":"x"}""" }
            else -> "{}"
        }
    })
    private val store = inMemoryPlatformServices().settings.open("eq_editor")
    private fun editor() = SharedEqEditorViewModel(
        engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, store = store,
    )

    /** Own bands that are not flat, a shape and a tone slider. */
    private fun shaped() = editor().also { vm ->
        vm.edit(0) { it.copy(gain = 3.0) }
        vm.chooseShape("warm")
        vm.setTone("bass", 2.0)
    }

    private fun SharedEqEditorViewModel.eq() = ui.value.eq

    @Test fun everyStartReplacesTheBandsClearsTheLayerAndCanBeUndoneInOneStep() {
        val starts = mapOf<String, (SharedEqEditorViewModel) -> Unit>(
            "blank" to { it.startBlank() },
            "fit" to { it.loadFromFit("iem") },
            "file" to { it.importFile("mine", "text") },
            "paste" to { it.paste("text") },
            "saved" to { it.loadDocument(fit, "Saved") },
        )
        for ((name, start) in starts) {
            store.remove("state")
            val vm = shaped()
            val before = vm.eq()
            val title = vm.ui.value.title
            assertFalse(vm.ui.value.replaced, name)
            start(vm)
            assertTrue(vm.ui.value.replaced, name)
            assertTrue(vm.eq().layer.isEmpty, name)
            assertEquals(if (name == "blank") 5 else 2, vm.eq().bands.size, name)
            assertFalse(vm.ui.value.canRestore, "$name is the Restore point")
            vm.undo()
            assertTrue(vm.eq().sameContent(before), "$name: ${vm.eq()}")
            assertEquals(title, vm.ui.value.title, name)
            assertFalse(vm.ui.value.replaced, name)
        }
    }

    @Test fun theOfferToUndoGoesAtTheNextChangeButNotWhenABandIsOnlyPicked() {
        val vm = shaped()
        vm.loadDocument(fit, "Saved")
        vm.select(1)
        assertTrue(vm.ui.value.replaced)
        vm.setTone("treble", 1.0)
        assertFalse(vm.ui.value.replaced)
        vm.setTone("treble", 0.0)
        assertFalse(vm.ui.value.replaced, "it does not come back")
    }

    @Test fun startingFromWhatIsAlreadyThereOffersNoUndo() {
        val vm = editor()
        vm.startBlank()
        assertFalse(vm.ui.value.replaced)
    }

    @Test fun blankTurnsAvoidClippingOnAsOneStepAndTheOtherStartsKeepTheSwitch() {
        val vm = editor()
        vm.setAutoClip(false)
        vm.edit(0) { it.copy(gain = 3.0) }
        vm.loadDocument(fit, "Saved")
        assertFalse(vm.ui.value.autoClip)
        vm.paste("text"); vm.importFile("mine", "text"); vm.loadFromFit("iem")
        assertFalse(vm.ui.value.autoClip)
        val before = vm.eq()
        vm.startBlank()
        assertTrue(vm.ui.value.autoClip)
        vm.undo()
        assertFalse(vm.ui.value.autoClip)
        assertTrue(vm.eq().sameContent(before), "one step")
    }

    @Test fun aSliderDragIsOneUndoStepAndTheLayerSurvivesARestart() {
        val vm = editor()
        vm.beginEdit()
        for (v in listOf(1.0, 2.0, 3.0)) vm.setTone("bass", v)
        vm.endEdit()
        vm.undo()
        assertTrue(vm.eq().layer.isEmpty)
        vm.redo()
        assertEquals(3.0, editor().eq().layer.tone("bass"))
    }

    @Test fun anExportCarriesTheShapeAndTone() {
        val vm = shaped()
        runBlocking { vm.export("apo") }
        val sent = Engine.json.decodeFromString(EqDocument.serializer(), exported.single())
        assertEquals(vm.eq().outputBands.map { it.fc to it.gain }, sent.bands.map { it.fc to it.gain })
        assertTrue(sent.bands.size > 1)
    }
}
