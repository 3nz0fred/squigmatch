package app.squigmatch.shared.apo

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The list of outputs that use a profile, and taking one away: it asks first, and asks again before Windows does. */
class ApoOutputsViewModelTest {
    private class Fake : EngineBridge {
        var protected = false
        var fail: String? = null
        var rows = mutableListOf("" to "all.txt", "{a}" to "ka.txt")
        val removes = mutableListOf<List<Any?>>()
        var waiting: () -> Unit = {}
        /** Runs inside a status call, before it answers. */
        var looking: (Any?) -> Unit = {}
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "apo_desk_status" -> looking(args.firstOrNull()).let { """{"found":true,"config_dir":"D:/apo","has_config":true,"block_readable":true,"assignments":[""" +
                rows.joinToString(",") { (g, f) -> """{"guid":"$g","label":"L$g","file":"$f","connected":${g.isEmpty()}}""" } + "]}" }
            "apo_desk_remove" -> {
                removes += args.toList()
                fail?.let { throw Engine.EngineError(it) }
                if (protected && args[3] != true) """{"ok":false,"needs_admin":true,"message":"No permission, so nothing was changed."}"""
                else {
                    waiting()
                    rows.removeAll { it.first == args[0] }
                    """{"ok":true,"needs_admin":false,"message":"Removed."}"""
                }
            }
            "problem_details" -> "null"
            else -> "{}"
        }
    }

    private val fake = Fake()
    private var folder: String? = "D:/apo"
    private val vm = ApoOutputsViewModel(Engine(fake), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined) { folder }

    private fun unplugged() = vm.ui.value.assignments.first { it.guid == "{a}" }

    @Test fun listsWhatIsAssigned() {
        vm.load()
        assertEquals(listOf("all.txt", "ka.txt"), vm.ui.value.assignments.map { it.file })
        assertEquals("D:/apo", vm.ui.value.configDir)
        assertEquals(true, vm.ui.value.found)
    }

    @Test fun anUnpluggedOutputIsRemovedOnlyAfterAYes() {
        vm.load()
        assertTrue(!unplugged().connected)
        vm.ask(unplugged())
        assertEquals("ka.txt", vm.ui.value.confirm?.file)
        assertTrue(fake.removes.isEmpty())
        vm.cancel()
        assertNull(vm.ui.value.confirm)
        vm.confirm()
        assertTrue(fake.removes.isEmpty())
        vm.ask(unplugged()); vm.confirm()
        assertEquals(listOf<Any?>("{a}", "ka.txt", "D:/apo", false), fake.removes.single())
        assertEquals("Removed.", vm.ui.value.message)
        assertNull(vm.ui.value.confirm)
        assertEquals(listOf("all.txt"), vm.ui.value.assignments.map { it.file })
    }

    @Test fun aRefusedWriteAsksBeforeWindowsDoes() {
        fake.protected = true
        vm.load(); vm.ask(unplugged()); vm.confirm()
        assertEquals("No permission, so nothing was changed.", vm.ui.value.askAdmin)
        assertTrue(!vm.ui.value.removing)
        var during: ApoOutputsUi? = null
        fake.waiting = { during = vm.ui.value }
        vm.confirmAdmin()
        assertEquals(listOf(false, true), fake.removes.map { it[3] })
        assertTrue(during!!.removing && during!!.admin)
        assertNull(vm.ui.value.askAdmin)
        assertNull(vm.ui.value.confirm)
        assertTrue(!vm.ui.value.admin && !vm.ui.value.removing)
    }

    @Test fun cancellingThePermissionQuestionSaysNothingChanged() {
        fake.protected = true
        vm.load(); vm.ask(unplugged()); vm.confirm(); vm.cancel()
        assertEquals("Nothing was changed.", vm.ui.value.message)
        vm.confirmAdmin()
        assertEquals(1, fake.removes.size)
    }

    @Test fun aFailureIsShownAndTheListIsReadAgain() {
        fake.fail = "config.txt changed since this list was shown, so nothing was removed. Check the list again."
        vm.load(); vm.ask(unplugged())
        fake.rows = mutableListOf("{a}" to "other.txt")
        vm.confirm()
        assertEquals(fake.fail, vm.ui.value.failure)
        assertEquals("other.txt", unplugged().file)
        vm.dismissFailure()
        assertNull(vm.ui.value.failure)
    }

    @Test fun theChosenFolderIsKept() {
        val store = inMemoryPlatformServices().settings.open(SettingsRepository.PREFS)
        SettingsRepository(store).update { it.copy(apoFolder = "D:/apo") }
        assertEquals("D:/apo", SettingsRepository(store).settings.value.apoFolder)
        SettingsRepository(store).update { it.copy(apoFolder = null) }
        assertNull(SettingsRepository(store).settings.value.apoFolder)
    }

    /** The engine is slow for the new folder: the question was asked about the old one's list. */
    @Test fun aListThatArrivesWhileTheQuestionIsOpenDoesNotMoveTheRemoval() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val slow = ApoOutputsViewModel(Engine(fake), scope, Dispatchers.IO) { folder }
        fun waitFor(what: () -> Boolean) {
            val end = System.currentTimeMillis() + 5000
            while (!what()) { assertTrue(System.currentTimeMillis() < end, "timed out"); Thread.sleep(5) }
        }
        slow.load()
        waitFor { !slow.ui.value.loading && slow.ui.value.assignments.isNotEmpty() }
        val row = slow.ui.value.assignments.first { it.guid == "{a}" }
        fake.looking = { if (it == "E:/new") gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        folder = "E:/new"
        slow.load()
        waitFor { slow.ui.value.loading }
        // the old folder's rows can't be pressed any more
        assertTrue(slow.ui.value.assignments.isEmpty())
        assertNull(slow.ui.value.found)
        slow.ask(row)
        gate.countDown()
        waitFor { !slow.ui.value.loading }
        slow.confirm()
        waitFor { fake.removes.isNotEmpty() }
        assertEquals("D:/apo", fake.removes.single()[2])
    }

    @Test fun theFolderTheListCameFromIsTheOneRemovedFrom() {
        vm.load(); vm.ask(unplugged())
        folder = "E:/other"
        vm.confirm()
        assertEquals("D:/apo", fake.removes.single()[2])
        assertNotNull(vm.ui.value.message)
    }
}
