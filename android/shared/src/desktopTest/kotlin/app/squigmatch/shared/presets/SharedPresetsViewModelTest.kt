package app.squigmatch.shared.presets

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.OnlineResultDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SharedPresetsViewModelTest {
    private val started = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val imported = mutableListOf<String>()
    /** The query and kind of every online search, in order. */
    private val searches = java.util.Collections.synchronizedList(mutableListOf<Pair<Any?, Any?>>())

    /** Online calls wait for [release], so a test can act while they are under way. */
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "online_preview" -> block("""{"id":"x","name":"Online"}""")
            "online_search" -> {
                searches += args[0] to args[2]
                when (args[0]) {
                    "slow" -> block("[]")
                    "held" -> block("""[{"name":"Found","raw":"f"}]""")
                    else -> "[]"
                }
            }
            "presets_import_text" -> {
                imported += args[0] as String
                """{"preset":{"id":1,"name":"${args[0]}"},"warnings":[]}"""
            }
            "presets_list" -> imported.joinToString(",", "[", "]") { """{"id":1,"name":"$it"}""" }
            else -> "[]"
        }

        private fun block(reply: String): String {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            return reply
        }
    })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun settle() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }

    private fun model(tab: SharedPresetTab = SharedPresetTab.Online) =
        SharedPresetsViewModel(engine, scope, Dispatchers.IO, SharedPresetsUi(tab = tab))

    @Test fun leavingDiscoverWhileAPreviewLoadsShowsNoError() {
        val vm = model()
        vm.selectOnline(OnlineResultDto(name = "A", raw = "a"))
        assertTrue(started.await(10, TimeUnit.SECONDS))
        vm.setTab(SharedPresetTab.Library)
        assertFalse(vm.ui.value.loading, "nothing is loading any more")
        release.countDown()
        settle()
        assertNull(vm.ui.value.error)
        assertFalse(vm.ui.value.loading)
        assertNull(vm.ui.value.selectedOnline, "a preview that never arrived is not left selected")
    }

    @Test fun aNewSearchReplacesTheOldOneWithoutAnError() {
        val vm = model()
        vm.setQuery("slow")
        vm.searchOnline()
        assertTrue(started.await(10, TimeUnit.SECONDS))
        vm.setQuery("quick")
        vm.searchOnline()
        release.countDown()
        settle()
        assertNull(vm.ui.value.error)
        assertFalse(vm.ui.value.loading)
    }

    @Test fun anImportedFileLosesItsEnding() {
        val vm = model(SharedPresetTab.Library)
        vm.importText("HD 650.txt", "Preamp: -3 dB")
        settle()
        vm.importText("My EQ v1.2.txt", "Preamp: -3 dB")
        settle()
        vm.importText(".txt", "Preamp: -3 dB")
        settle()
        assertEquals(listOf("HD 650", "My EQ v1.2", "Imported EQ"), imported)
    }

    private fun searched(vm: SharedPresetsViewModel, query: String) {
        vm.setQuery(query)
        vm.searchOnline()
        settle()
    }

    @Test fun aKindChosenInTheLibraryIsSearchedWhenDiscoverIsOpened() {
        val vm = model()
        searched(vm, "quick")
        vm.setTab(SharedPresetTab.Library)
        settle()
        vm.setKind("iem")
        settle()
        assertEquals(1, searches.size, "nothing is searched while Discover is closed")
        vm.setTab(SharedPresetTab.Online)
        settle()
        assertEquals(listOf<Pair<Any?, Any?>>("quick" to null, "quick" to "iem"), searches.toList())
        vm.setTab(SharedPresetTab.Library)
        vm.setTab(SharedPresetTab.Online)
        settle()
        assertEquals(2, searches.size, "the results already match")
    }

    @Test fun aKindResetByAnImportIsSearchedWhenDiscoverIsOpened() {
        val vm = model()
        vm.setKind("headphone")
        searched(vm, "quick")
        vm.importText("My EQ.txt", "Preamp: -3 dB")
        settle()
        vm.setTab(SharedPresetTab.Online)
        settle()
        assertEquals(listOf<Pair<Any?, Any?>>("quick" to "headphone", "quick" to null), searches.toList())
    }

    @Test fun aSearchThatEndsAfterAnImportLeavesTheImportedPresetSelected() {
        val vm = model()
        vm.setQuery("held")
        vm.searchOnline()
        assertTrue(started.await(10, TimeUnit.SECONDS))
        vm.importText("My EQ.txt", "Preamp: -3 dB")
        runBlocking {
            withTimeout(10_000) { vm.ui.first { it.selectedPreset?.name == "My EQ" } }
        }
        release.countDown()
        settle()
        assertEquals("My EQ", vm.ui.value.selectedPreset?.name)
        assertTrue(vm.ui.value.previewInLibrary)
        assertNull(vm.ui.value.selectedOnline)
        assertEquals(listOf("Found"), vm.ui.value.results.map { it.name }, "the results are kept for Discover")
        assertFalse(vm.ui.value.loading)
        assertEquals(1, searches.size)
    }
}
