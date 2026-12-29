package app.squigmatch.shared.apo

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** "Push to APO" asks first, and asks separately before replacing a file SquigMatch didn't write. */
class ApoPushViewModelTest {
    private val eq = EqDocument(-1.0, listOf(EqBandDto("PK", 1000.0, 2.0, 1.0, true)))

    private class Fake : EngineBridge {
        var foreign = false
        /** The file appears between the preview and the push. */
        var appears = false
        var fail: String? = null
        val pushes = mutableListOf<Boolean>()   // overwrite
        /** Windows refuses the write until administrator rights are allowed. */
        var protected = false
        var decline = false
        val asked = mutableListOf<Boolean>()    // allow_admin of every push call
        /** Runs inside the elevated call, where the real one waits for Windows. */
        var waiting: () -> Unit = {}
        var previews = 0
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "apo_desk_preview" -> {
                previews++
                """{"file":"peace.txt","uses_file":["Speakers"],"needs_overwrite":$foreign,"replaces":"${if (foreign) "foreign" else "none"}"}"""
            }
            "apo_desk_push" -> {
                val overwrite = args[4] as Boolean
                assertNull(args[3])
                if (appears) { foreign = true; appears = false }
                fail?.let { throw Engine.EngineError(it) }
                if (foreign && !overwrite) throw Engine.EngineError("peace.txt already exists")
                val allowAdmin = args[5] as Boolean
                asked += allowAdmin
                if (protected && !allowAdmin) return """{"ok":false,"needs_admin":true,"message":"No permission, so nothing was changed."}"""
                if (allowAdmin) waiting()
                if (allowAdmin && decline) throw Engine.EngineError("Windows didn't give administrator permission, so nothing was changed.")
                pushes += overwrite
                """{"ok":true,"message":"Active in Equalizer APO: peace.txt for Speakers."}"""
            }
            "problem_details" ->
                if (args[0] == "peace.txt already exists") """{"code":"apo_foreign_file","data":{"file":"peace.txt"}}""" else "null"
            else -> "{}"
        }
    }

    private val fake = Fake()
    private val said = mutableListOf<String>()
    private val vm = ApoPushViewModel(Engine(fake), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)

    private fun request() = vm.request("peace", say = { said += it }) { eq }

    @Test fun nothingIsWrittenBeforeTheUserAgrees() {
        request()
        assertEquals("peace.txt", vm.ui.value.preview?.file)
        assertTrue(fake.pushes.isEmpty())
        vm.cancel()
        assertNull(vm.ui.value.preview)
        assertTrue(fake.pushes.isEmpty())
    }

    @Test fun confirmingPushesWithoutOverwrite() {
        request(); vm.confirm()
        assertEquals(listOf(false), fake.pushes)
        assertNull(vm.ui.value.preview)
        assertEquals("Active in Equalizer APO: peace.txt for Speakers.", said.single())
    }

    @Test fun someoneElsesFileIsAskedAboutSeparately() {
        fake.foreign = true
        request(); vm.confirm()
        assertTrue(vm.ui.value.askReplace)
        assertTrue(fake.pushes.isEmpty())
        vm.confirmReplace()
        assertEquals(listOf(true), fake.pushes)
    }

    @Test fun aFileThatAppearedSinceThePreviewIsAskedAboutAgain() {
        request()
        fake.appears = true
        vm.confirm()
        assertTrue(vm.ui.value.askReplace)
        assertNotNull(vm.ui.value.preview)
        assertTrue(fake.pushes.isEmpty())
        assertEquals(2, fake.previews)
        vm.confirmReplace()
        assertEquals(listOf(true), fake.pushes)
    }

    @Test fun aRefusedWriteAsksBeforeWindowsDoes() {
        fake.protected = true
        request(); vm.confirm()
        assertEquals("No permission, so nothing was changed.", vm.ui.value.askAdmin)
        assertEquals(listOf(false), fake.asked)
        assertTrue(fake.pushes.isEmpty() && said.isEmpty() && !vm.ui.value.busy)
        var during: ApoPushUi? = null
        fake.waiting = { during = vm.ui.value }
        vm.confirmAdmin()
        assertEquals(listOf(false, true), fake.asked)
        assertTrue(during!!.pushing && during!!.admin)     // the window stays open, and says why
        assertNull(vm.ui.value.preview)
        assertNull(vm.ui.value.askAdmin)
        assertEquals("Active in Equalizer APO: peace.txt for Speakers.", said.single())
    }

    @Test fun cancellingThePermissionQuestionSaysNothingChanged() {
        fake.protected = true
        request(); vm.confirm()
        vm.cancel()
        assertEquals(listOf(false), fake.asked)
        assertNull(vm.ui.value.preview)
        assertEquals("Nothing was changed.", said.single())
        vm.confirmAdmin()     // nothing left to continue
        assertEquals(listOf(false), fake.asked)
    }

    @Test fun aDeclineAtWindowsIsToldAndNothingChanges() {
        fake.protected = true
        fake.decline = true
        request(); vm.confirm(); vm.confirmAdmin()
        assertEquals("Windows didn't give administrator permission, so nothing was changed.", said.single())
        assertEquals(said.single(), vm.ui.value.failure)
        assertTrue(fake.pushes.isEmpty() && !vm.ui.value.pushing && !vm.ui.value.admin)
    }

    @Test fun replacingAForeignFileKeepsThatAnswerThroughThePermissionQuestion() {
        fake.foreign = true
        fake.protected = true
        request(); vm.confirm(); vm.confirmReplace()
        assertNotNull(vm.ui.value.askAdmin)
        assertTrue(!vm.ui.value.askReplace)
        vm.confirmAdmin()
        assertEquals(listOf(true), fake.pushes)
    }

    @Test fun aFailureIsReported() {
        fake.fail = "No output would play this profile. Nothing was changed."
        request(); vm.confirm()
        assertEquals(fake.fail, said.single())
        assertNull(vm.ui.value.preview)
    }
}
