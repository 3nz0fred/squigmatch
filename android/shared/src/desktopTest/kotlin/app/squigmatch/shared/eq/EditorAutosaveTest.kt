package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.platform.inMemoryPlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The desktop editor's EQ survives a restart. */
class EditorAutosaveTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })
    private val store = inMemoryPlatformServices().settings.open("eq_editor")
    private fun editor() = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, store = store)

    @Test fun editsAreRestoredAtStart() {
        val first = editor()
        first.edit(0) { it.copy(gain = 4.5) }
        first.setPreamp(-4.5)
        val again = editor()
        assertEquals(first.ui.value.eq.bands, again.ui.value.eq.bands)
        assertEquals(-4.5, again.ui.value.eq.preamp)
        assertFalse(again.ui.value.canUndo)
    }

    @Test fun theTitleAndUndoneStateAreKeptToo() {
        val first = editor()
        first.loadDocument(app.squigmatch.shared.EqDocument(-2.0, listOf(app.squigmatch.shared.EqBandDto("PK", 500.0, 2.0, 1.0, true))), "My preset")
        first.edit(0) { it.copy(gain = 6.0) }
        first.undo()
        val again = editor()
        assertEquals("My preset", again.ui.value.title)
        assertEquals(2.0, again.ui.value.eq.bands.single().gain)
    }

    @Test fun aDragIsSavedWhenItEnds() {
        val first = editor()
        first.beginEdit()
        first.edit(0) { it.copy(gain = 3.0) }
        first.endEdit()
        assertEquals(3.0, editor().ui.value.eq.bands[0].gain)
    }

    private fun editorOn(s: app.squigmatch.shared.platform.SettingsStore, writer: java.util.concurrent.Executor? = null) =
        SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, store = s, writer = writer)

    @Test fun damagedSavedDataIsKeptAndNeverOverAnEarlierCopy() {
        store.putString("state", "{first"); editor().setPreamp(-1.0)
        store.putString("state", "{second"); editor().setPreamp(-2.0)
        assertEquals("{first", store.getString("state_bad"))
        assertEquals("{second", store.getString("state_bad2"))
    }

    @Test fun aFailedSaveIsTriedAgainAndThenReported() {
        var failures = 1
        val flaky = object : app.squigmatch.shared.platform.SettingsStore by store {
            override fun putString(key: String, value: String?) {
                if (failures-- > 0) throw java.io.IOException("locked")
                store.putString(key, value)
            }
        }
        val vm = editorOn(flaky)
        vm.setPreamp(-3.0)
        assertEquals(-3.0, editor().ui.value.eq.preamp)
        failures = 100
        vm.setPreamp(-4.0)
        assertTrue(vm.ui.value.message.orEmpty().contains("couldn't be saved"), vm.ui.value.message)
        failures = 0
        vm.setPreamp(-5.0)
        assertEquals(-5.0, editor().ui.value.eq.preamp)
    }

    @Test fun savingLeavesTheCallersThread() {
        val queued = mutableListOf<Runnable>()
        val vm = editorOn(store) { queued += it }
        vm.setPreamp(-6.0)
        assertEquals(null, store.getString("state"))
        queued.forEach { it.run() }
        assertEquals(-6.0, editor().ui.value.eq.preamp)
    }

    @Test fun damagedSavedDataStartsFresh() {
        store.putString("state", "{nonsense")
        assertEquals(5, editor().ui.value.eq.bands.size)
    }
}
