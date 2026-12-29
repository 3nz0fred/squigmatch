package app.squigmatch.shared.presets

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedBytes
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.SaveResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Import, export, kinds and progress of the desktop's preset library. */
class PresetLibraryFilesTest {
    private val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, List<Any?>>>())
    private var fail: String? = null
    private var warnings = "[]"
    private val polled = CountDownLatch(1)
    private var waitForPoll = false

    private val library = """[{"id":1,"name":"Ear","kind":"iem","favourite":false},{"id":2,"name":"Cup","kind":"headphone"},{"id":3,"name":"Loose"}]"""

    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            fail?.let { if (fn.startsWith("presets_import") || fn.startsWith("presets_export") || fn == "eq_export_named") throw Engine.EngineError(it) }
            return when (fn) {
                "presets_list" -> if (calls.any { it.first == "presets_import_text" }) library.removeSuffix("]") + ",{\"id\":9,\"name\":\"New\"}]" else library
                "presets_import_all" -> """{"added":2,"skipped":1,"warnings":$warnings}"""
                "presets_import_text" -> """{"preset":{"id":9,"name":"${args[0]}"},"warnings":$warnings}"""
                "presets_export_all" -> """{"name":"SquigMatch presets.json","text":"{}"}"""
                "eq_export_named" -> """{"name":"Ear ${args[2]}.txt","text":"Preamp: 0 dB"}"""
                "online_progress" -> "Downloading the AutoEq index...".also { polled.countDown() }
                "online_search" -> { if (waitForPoll) { polled.await(10, TimeUnit.SECONDS); Thread.sleep(200) }; "[]" }
                else -> "[]"
            }
        }
    })

    private class Picker : FilePicker {
        var open: OpenResult<PickedText> = OpenResult.Cancelled
        var save: SaveResult = SaveResult.Saved
        val saved = mutableListOf<Triple<String, String, List<String>>>()
        var asked: List<String> = emptyList()
        override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> = open.also { asked = extensions }
        override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = OpenResult.Cancelled
        override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult {
            saved += Triple(suggestedName, text, extensions)
            return save
        }
        override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult = save
    }

    private val files = Picker()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private fun model(ui: SharedPresetsUi = SharedPresetsUi()) = SharedPresetsViewModel(engine, scope, Dispatchers.Unconfined, ui)
    private fun settle() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
    private fun named(fn: String) = calls.filter { it.first == fn }.map { it.second }
    private fun picked(name: String, text: String = "x") { files.open = OpenResult.Picked(PickedText(name, text)) }

    @Test fun aLibraryFileAndATextFileGoToTheirOwnCalls() {
        val vm = model()
        picked("SquigMatch presets.JSON", "\uFEFF{\"presets\":[]}")
        vm.importFrom(files); settle()
        assertEquals(listOf("txt", "json"), files.asked)
        assertEquals(listOf(listOf<Any?>("{\"presets\":[]}")), named("presets_import_all"), "a byte order mark is not passed on")
        assertEquals("Imported 2 presets; 1 already in My Library.", vm.ui.value.message)
        assertNull(vm.ui.value.importReport, "nothing was skipped as unreadable")
        picked("HD 650.txt")
        vm.importFrom(files); settle()
        assertEquals("HD 650", named("presets_import_text").single()[0])
    }

    @Test fun linesTheEngineSkippedAreListed() {
        warnings = """["preset 2 skipped: no name"]"""
        val vm = model()
        picked("a.json")
        vm.importFrom(files); settle()
        assertEquals(listOf("preset 2 skipped: no name"), vm.ui.value.importReport?.warnings)
        vm.dismissImportReport()
        assertNull(vm.ui.value.importReport)
    }

    @Test fun aFileThatCannotBeOpenedIsSaidAndACancelIsNot() {
        val vm = model()
        vm.importFrom(files); settle()
        assertNull(vm.ui.value.error)
        files.open = OpenResult.Failed("Access is denied.")
        vm.importFrom(files); settle()
        assertEquals("Couldn't open the file: Access is denied.", vm.ui.value.error)
        assertTrue(named("presets_import_text").isEmpty() && named("presets_import_all").isEmpty())
    }

    @Test fun aBadFileIsSaidInTheEnginesWords() {
        fail = "This is not a SquigMatch preset file (no 'presets' list)."
        val vm = model()
        picked("a.json")
        vm.importFrom(files); settle()
        assertEquals(fail, vm.ui.value.error)
    }

    @Test fun theLibraryIsExportedWholeOrFavouritesOnly() {
        val vm = model(SharedPresetsUi(library = listOf(PresetDto(favourite = true))))
        vm.exportLibraryTo(files, "all"); settle()
        vm.exportLibraryTo(files, "favourites"); settle()
        assertEquals(listOf(listOf<Any?>("all"), listOf<Any?>("favourites")), named("presets_export_all"))
        assertEquals(Triple("SquigMatch presets.json", "{}", listOf("json")), files.saved.first())
        assertEquals("Saved the presets.", vm.ui.value.message, "the dialog may have been given another name")
    }

    @Test fun exportingFavouritesWithNoneSaysSo() {
        val vm = model()
        vm.exportLibraryTo(files, "favourites"); settle()
        assertTrue(files.saved.isEmpty() && named("presets_export_all").isEmpty())
        assertEquals("No favourites yet. Use the star on a preset to add it here.", vm.ui.value.message)
    }

    @Test fun aPresetIsExportedInEachFormatTheAndroidAppOffers() {
        assertEquals(listOf("apo", "autoeq", "wavelet"), PRESET_FORMATS.map { it.first })
        val vm = model()
        for ((format, _) in PRESET_FORMATS) { vm.exportPresetTo(files, PresetDto(name = "Ear"), format); settle() }
        assertEquals(listOf("Ear apo.txt", "Ear autoeq.txt", "Ear wavelet.txt"), files.saved.map { it.first })
    }

    @Test fun aSaveThatFailsIsSaid() {
        files.save = SaveResult.Failed("The disk is full.")
        val vm = model()
        vm.exportLibraryTo(files, "all"); settle()
        assertEquals("Couldn't save the file: The disk is full.", vm.ui.value.error)
        files.save = SaveResult.Cancelled
        vm.exportLibraryTo(files, "all"); settle()
        assertNull(vm.ui.value.error)
        assertNull(vm.ui.value.message)
    }

    @Test fun theKindChipsNarrowTheLibraryAndBackAgain() {
        val vm = model()
        vm.load(); settle()
        assertEquals(3, vm.ui.value.items.size)
        vm.setKind("headphone"); settle()
        assertEquals(listOf("Cup"), vm.ui.value.items.map { it.name })
        assertEquals("Cup", vm.ui.value.selectedPreset?.name, "what is shown is what is listed")
        assertEquals(3, vm.ui.value.library.size, "nothing is removed")
        vm.setKind(null); settle()
        assertEquals(3, vm.ui.value.items.size)
    }

    @Test fun aKindChipSearchesOnlineAgain() {
        val vm = model(SharedPresetsUi(tab = SharedPresetTab.Online, query = "hd"))
        vm.setKind("iem"); settle()
        assertTrue(named("online_search").isEmpty(), "nothing has been searched yet")
        vm.searchOnline(); settle()
        vm.setKind("headphone"); settle()
        assertEquals(listOf("iem", "headphone"), named("online_search").map { it[2] })
    }

    @Test fun anImportedPresetIsShownAndSelectedWhateverWasNarrowingTheList() {
        for (start in listOf(SharedPresetsUi(kind = "iem"), SharedPresetsUi(query = "ear"), SharedPresetsUi(tab = SharedPresetTab.Favourites),
            SharedPresetsUi(tab = SharedPresetTab.Online, query = "hd"))) {
            calls.clear()
            val vm = model(start)
            vm.importText("New.txt", "x"); settle()
            assertEquals("New", vm.ui.value.selectedPreset?.name, "$start")
            assertTrue(vm.ui.value.items.any { it.name == "New" }, "$start: ${vm.ui.value.items}")
            assertEquals(SharedPresetTab.Library, vm.ui.value.tab)
        }
    }

    @Test fun aKindChipRepeatsTheSearchThatIsShownNotTheTextInTheField() {
        val vm = model(SharedPresetsUi(tab = SharedPresetTab.Online, query = "hd 600"))
        vm.searchOnline(); settle()
        vm.setQuery("")
        vm.setKind("iem"); settle()
        vm.setQuery("half typ")
        vm.setKind("headphone"); settle()
        assertEquals(listOf("hd 600", "hd 600", "hd 600"), named("online_search").map { it[0] })
    }

    @Test fun aSearchShowsTheEnginesProgress() {
        waitForPoll = true
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val vm = SharedPresetsViewModel(engine, scope, Dispatchers.IO, SharedPresetsUi(tab = SharedPresetTab.Online, query = "hd"))
        val watcher = CoroutineScope(Dispatchers.Unconfined).launch { vm.ui.collect { seen += it.progress } }
        vm.searchOnline(); settle()
        assertTrue("Downloading the AutoEq index..." in seen, "$seen")
        watcher.cancel()
        assertEquals("", vm.ui.value.progress)
    }
}
