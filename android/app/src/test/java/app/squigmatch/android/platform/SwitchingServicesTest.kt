package app.squigmatch.android.platform

import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.inMemoryPlatformServices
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
