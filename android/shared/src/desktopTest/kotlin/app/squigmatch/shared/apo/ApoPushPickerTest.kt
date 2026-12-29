package app.squigmatch.shared.apo

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The push question's output and profile name: what was shown is what is written. */
class ApoPushPickerTest {
    private class Fake : EngineBridge {
        var found = true
        var everyOutputHasItsOwn = false
        var protected = false
        /** What a preview shows now; a push told about an older one is refused. */
        var seen = "1"
        /** The arguments of each call after the EQ: preview (name, guid, folder), push (name, guid, folder, ...). */
        val previews = mutableListOf<List<Any?>>()
        val pushes = mutableListOf<List<Any?>>()
        val statusFolders = mutableListOf<Any?>()
        /** Runs inside a preview, before it answers. */
        var previewing: (String) -> Unit = {}

        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "apo_desk_status" -> {
                statusFolders += args.firstOrNull()
                """{"found":$found,"assignments":[{"guid":"{b}","label":"KA15","file":"ka.txt","connected":true}],"outputs":[
                    {"guid":"{a}","label":"Speakers","active":true,"apo_installed":true},
                    {"guid":"{b}","label":"KA15","active":false,"apo_installed":true},
                    {"guid":"{c}","label":"HDMI","active":true,"apo_installed":false}]}"""
            }
            "apo_desk_preview" -> {
                val name = args[1] as String
                val guid = args[2] as String?
                previewing(name)
                if (!found) throw Engine.EngineError("Equalizer APO's config folder was not found on this PC.")
                if (everyOutputHasItsOwn && guid == null) throw Engine.EngineError("Nothing would play it.")
                if (name == "config") throw Engine.EngineError("config.txt is Equalizer APO's own settings file.")
                previews += args.drop(1)
                """{"file":"$name.txt","uses_file":["${guid ?: "all"}"],"seen":"$seen"}"""
            }
            "apo_desk_push" -> {
                pushes += args.drop(1)
                if (args[6] != seen) throw Engine.EngineError("It changed since.")
                if (protected && args[5] != true) """{"ok":false,"needs_admin":true,"message":"No permission."}"""
                else """{"ok":true,"message":"Active."}"""
            }
            "problem_details" -> when (args[0]) {
                "Nothing would play it." -> """{"code":"apo_reaches_nothing","data":{}}"""
                "config.txt is Equalizer APO's own settings file." -> """{"code":"apo_reserved_name","data":{}}"""
                "It changed since." -> """{"code":"apo_changed_since_preview","data":{}}"""
                else -> "null"
            }
            else -> "{}"
        }
    }

    private val fake = Fake()
    private val said = mutableListOf<String>()
    private var folder: String? = null
    private val vm = ApoPushViewModel(
        Engine(fake), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined,
        configDir = { folder }, debounceMs = 0,
    )

    private fun request() = vm.request("peace", say = { said += it }) { EqDocument(0.0, emptyList()) }

    @Test fun aWarningTheQuestionAlreadyShowsIsNotRepeated() {
        val p = ApoPreviewDto(
            keepsOwn = listOf(ApoOwnProfileDto("KA15", "ka.txt")), notInstalled = listOf("HDMI"),
            warnings = listOf("Equalizer APO isn't installed on HDMI: run its Configurator.", "Keeping their own profile: KA15 (ka.txt).", "This EQ can clip."),
        )
        assertEquals(listOf("This EQ can clip."), p.otherWarnings())
        assertEquals(p.warnings, p.copy(keepsOwn = emptyList(), notInstalled = emptyList()).otherWarnings())
    }

    @Test fun offersAllOutputsAndEachOutput() {
        request()
        assertEquals(
            listOf("" to "All other outputs", "{a}" to "Speakers", "{b}" to "KA15 (not connected)", "{c}" to "HDMI (Equalizer APO not installed)"),
            vm.ui.value.outputs.map { it.guid to it.label },
        )
        assertEquals("", vm.ui.value.outputGuid)
        assertEquals("peace", vm.ui.value.name)
    }

    @Test fun thePreviewShownIsWhatIsPushed() {
        folder = "D:/apo"
        request()
        vm.chooseOutput("{a}")
        vm.rename("mine")
        assertEquals("mine.txt", vm.ui.value.preview?.file)
        assertEquals(listOf("mine", "{a}", "D:/apo"), fake.previews.last())
        vm.confirm()
        assertEquals(fake.previews.last(), fake.pushes.single().take(3))
        assertEquals(listOf<Any?>("D:/apo"), fake.statusFolders)
    }

    @Test fun nothingCanBeConfirmedWhileThePreviewIsBeingLookedUp() {
        request()
        var checked = false
        fake.previewing = {
            checked = true
            assertTrue(vm.ui.value.checking)
            vm.confirm()
        }
        vm.chooseOutput("{a}")
        assertTrue(checked && fake.pushes.isEmpty() && !vm.ui.value.checking)
    }

    @Test fun changingTheOutputCancelsTheOldConfirmation() {
        fake.protected = true
        request(); vm.confirm()
        assertNotNull(vm.ui.value.askAdmin)
        vm.chooseOutput("{a}")
        assertNull(vm.ui.value.askAdmin)
        vm.confirmAdmin()
        assertEquals(1, fake.pushes.size)
    }

    @Test fun aChoiceThatReachesNothingKeepsTheQuestionOpenToChooseAgain() {
        fake.everyOutputHasItsOwn = true
        request()
        assertTrue(vm.ui.value.open)
        assertNull(vm.ui.value.preview)
        assertEquals("Nothing would play it.", vm.ui.value.previewError)
        vm.confirm()
        assertTrue(fake.pushes.isEmpty())
        vm.chooseOutput("{a}")
        assertNull(vm.ui.value.previewError)
        vm.confirm()
        assertEquals("{a}", fake.pushes.single()[1])
    }

    @Test fun aRefusedNameIsShownAndCanBeChanged() {
        request()
        vm.rename("config")
        assertNull(vm.ui.value.preview)
        assertNotNull(vm.ui.value.previewError)
        vm.rename("peace")
        assertEquals("peace.txt", vm.ui.value.preview?.file)
    }

    @Test fun aChangeSinceThePreviewShowsTheNewOneAndWritesNothingUnasked() {
        request()
        fake.seen = "2"
        vm.confirm()
        assertEquals("1", fake.pushes.single()[5])
        assertEquals("2", vm.ui.value.preview?.seen)
        assertEquals("It changed since.", vm.ui.value.notice)
        assertTrue(vm.ui.value.open && !vm.ui.value.busy && !vm.ui.value.failed && said.isEmpty())
        vm.confirm()
        assertEquals("2", fake.pushes.last()[5])
        assertEquals(listOf("Active."), said)
        assertNull(vm.ui.value.notice)
    }

    @Test fun aChangeSinceThePreviewIsAlsoCaughtBeforeTheAdministratorWrite() {
        fake.protected = true
        request(); vm.confirm()
        fake.seen = "2"
        vm.confirmAdmin()
        assertNull(vm.ui.value.askAdmin)
        assertNotNull(vm.ui.value.notice)
        vm.confirmAdmin()
        assertEquals(2, fake.pushes.size)
    }

    @Test fun theChosenFolderIsPartOfTheQuestion() {
        folder = "D:/apo"
        request()
        assertEquals("D:/apo", vm.ui.value.folder)
    }

    @Test fun withoutApoItSaysWhereToChooseTheFolder() {
        fake.found = false
        request()
        assertTrue(!vm.ui.value.open && !vm.ui.value.busy)
        assertEquals("Equalizer APO's config folder was not found on this PC. You can choose the folder in Settings.", said.single())
    }
}
