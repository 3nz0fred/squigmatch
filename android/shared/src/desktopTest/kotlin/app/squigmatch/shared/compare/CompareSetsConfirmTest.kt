package app.squigmatch.shared.compare

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Deleting a saved comparison, or saving over one, asks first. */
class CompareSetsConfirmTest {
    private val calls = mutableListOf<String>()
    private var listFails = false
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "cmp_sets_list" -> if (listFails) throw Engine.EngineError("disk") else """[{"id":"a1","name":"Bass heads","curves":3}]"""
            "cmp_sets_save" -> { calls += "save ${args[0]}"; """{"id":"a1","name":"${args[0]}","curves":1}""" }
            "cmp_sets_delete" -> { calls += "delete ${args[0]}"; "[]" }
            else -> "{}"
        }
    })
    private val vm = SharedCompareViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)
        .also { it.refreshSets(); calls.clear() }

    @Test fun deletingAsksFirst() {
        vm.askDeleteSet("a1")
        assertEquals("Bass heads", vm.ui.value.setsConfirm?.name)
        assertEquals(emptyList<String>(), calls)
        vm.cancelSetsConfirm()
        assertNull(vm.ui.value.setsConfirm)
        vm.askDeleteSet("a1"); vm.confirmSets()
        assertEquals(listOf("delete a1"), calls)
    }

    @Test fun savingOverASetAsksFirstWhateverTheCase() {
        vm.saveSet("bass heads ")
        assertEquals("Bass heads", vm.ui.value.setsConfirm?.name)
        assertEquals(emptyList<String>(), calls)
        vm.confirmSets()
        assertEquals(listOf("save bass heads"), calls)
    }

    @Test fun nothingIsSavedWhenTheSetsCannotBeChecked() {
        listFails = true
        vm.saveSet("Bass heads")
        assertEquals(emptyList<String>(), calls)
        assertEquals(true, vm.ui.value.message?.contains("nothing was saved"))
    }

    @Test fun aNewNameIsSavedAtOnce() {
        vm.saveSet("Travel")
        assertNull(vm.ui.value.setsConfirm)
        assertEquals(listOf("save Travel"), calls)
    }
}
