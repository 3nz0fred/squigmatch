package app.squigmatch.desktop

import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.settings.appSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Closing the window while the app is talking to a device. */
class CloseGuardTest {
    @Test fun onlyAnInstalledCopyCanUpdateItself() {
        val dir = java.nio.file.Files.createTempDirectory("squigmatch-test-installed").toFile()
        try {
            val exe = java.io.File(dir, "SquigMatch.exe").apply { writeText("") }.path
            assertEquals(null, installedFolder(null))
            java.io.File(dir, "app").mkdirs(); java.io.File(dir, "app/SquigMatch.cfg").writeText("")
            assertEquals(null, installedFolder(exe), "unpacked from a zip")
            java.io.File(dir, "unins000.exe").writeText("")
            assertEquals(dir.absoluteFile, installedFolder(exe))
        } finally { dir.deleteRecursively() }
    }

    @Test fun aRunningDeviceOperationMakesTheWindowWait() =
        assertEquals(CloseStep.Wait, closeStep(waited = false, busy = "Writing to the FiiO KA15…", failed = false))

    @Test fun nothingRunningClosesAtOnceEvenWithAnOldError() =
        assertEquals(CloseStep.Close, closeStep(waited = false, busy = null, failed = true))

    @Test fun afterWaitingItClosesWhenAllWentWell() =
        assertEquals(CloseStep.Close, closeStep(waited = true, busy = null, failed = false))

    @Test fun quittingSavesAgainWhatCouldNotBeSaved() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val dir = java.nio.file.Files.createTempDirectory("squigmatch-quit").toFile()
        try {
            val file = java.io.File(dir, "settings.json")
            val files = DesktopSettingsFiles(file)
            val settings = files.appSettings()
            settings.update { it.copy(theme = "light") }
            settings.flush()
            val held = java.nio.channels.FileChannel.open(
                file.toPath(), java.nio.file.StandardOpenOption.READ,
                com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE,
            )
            settings.update { it.copy(theme = "dark") }
            settings.flush()
            held.close()
            var stopped = false
            lastWork({ stopped = true }, files, settings)
            assertEquals(true, stopped)
            assertEquals("dark", DesktopSettingsFiles(file).appSettings().settings.value.theme)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun afterWaitingAProblemStaysOnScreen() =
        assertEquals(CloseStep.Stay, closeStep(waited = true, busy = null, failed = true))
}
