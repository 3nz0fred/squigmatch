package app.squigmatch.android.platform

import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.inMemoryPlatformServices
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwitchingServicesTest {
    private fun switching(): SwitchingServices {
        val base = inMemoryPlatformServices()
        return SwitchingServices(base.settings, base.clipboard, base.sharer, base.urls)
    }

    @Test
    fun withNoActivityAPickerSaysSoInsteadOfWaiting() = runBlocking {
        val s = switching().services
        assertTrue(s.files.openText("x") is OpenResult.Failed)
        assertTrue(s.files.saveText("a.txt", "t") is SaveResult.Failed)
    }

    @Test
    fun theFilesOfTheActivityNowOnScreenAnswer() = runBlocking {
        val sw = switching()
        val first = inMemoryPlatformServices()
        sw.attach(first)
        assertEquals(OpenResult.Cancelled, sw.services.files.openText("x"))
        // a new Activity (after a rotation) takes over; the services the view models hold are the same object
        val held = sw.services
        val second = inMemoryPlatformServices().let {
            it.copy2(object : app.squigmatch.shared.platform.FilePicker by it.files {
                override suspend fun openText(title: String, extensions: List<String>) = OpenResult.Picked(PickedText("a.txt", "hi"))
            })
        }
        sw.attach(second)
        assertEquals("hi", (held.files.openText("x") as OpenResult.Picked).value.text)
    }

    @Test
    fun settingsAreOneStoreWhoeverIsOnScreen() {
        val base = inMemoryPlatformServices()
        val sw = SwitchingServices(base.settings, base.clipboard, base.sharer, base.urls)
        assertTrue(sw.services.settings === base.settings)
    }
}

private fun app.squigmatch.shared.platform.PlatformServices.copy2(files: app.squigmatch.shared.platform.FilePicker) =
    app.squigmatch.shared.platform.PlatformServices(settings, files, clipboard, sharer, urls)

class PendingResultTest {
    @Test
    fun aResultThatArrivesAtANewActivitysBridgeResumesTheOriginalRequest() = runBlocking {
        val pending = PendingResult()
        val result = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pending.request { /* the old Activity launched it */ } }
        assertTrue(pending.isWaiting())
        // the Activity was recreated; its re-registered launcher's callback delivers to the same holder
        pending.finish("content://picked")
        assertEquals("content://picked", result.await())
        assertEquals(false, pending.isWaiting())
    }

    @Test
    fun finishingForGoodResolvesAWaitingRequestAsCancelled() = runBlocking {
        val sw = SwitchingServices(inMemoryPlatformServices().settings, inMemoryPlatformServices().clipboard, inMemoryPlatformServices().sharer, inMemoryPlatformServices().urls)
        val real = inMemoryPlatformServices()
        sw.attach(real)
        val result = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { sw.pending.request { } }
        sw.detach(real)                     // onDestroy with isFinishing and not a configuration change
        assertEquals(null, result.await())
        assertTrue(sw.services.files.openText("x") is OpenResult.Failed)   // and the old Activity is no longer held
    }

    @Test
    fun aSecondRequestCancelsTheFirst() = runBlocking {
        val pending = PendingResult()
        val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pending.request { } }
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pending.request { } }
        assertEquals(null, first.await())
        pending.finish("b")
        assertEquals("b", second.await())
    }

    @Test
    fun aServicesThatIsNotTheCurrentOneCannotCancelThePendingPick() = runBlocking {
        val base = inMemoryPlatformServices()
        val sw = SwitchingServices(base.settings, base.clipboard, base.sharer, base.urls)
        val live = inMemoryPlatformServices()
        val other = inMemoryPlatformServices()      // a second Activity instance, finishing
        sw.attach(live)
        val result = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { sw.pending.request { } }
        sw.detach(other)
        assertTrue(sw.pending.isWaiting())
        sw.pending.finish("content://x")
        assertEquals("content://x", result.await())
    }
}
