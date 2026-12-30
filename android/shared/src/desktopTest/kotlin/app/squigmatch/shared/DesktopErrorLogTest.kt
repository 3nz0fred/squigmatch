package app.squigmatch.shared

import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assertions.*

class DesktopErrorLogTest {
    @Test fun boundedAndPrivate(@TempDir dir: Path) {
        val file = dir.resolve("error.log").toFile()
        file.writeText("x".repeat(DesktopErrorLog.LIMIT))
        val error = IllegalStateException("Bearer secret-token 40:ED:98:00:00:01 private-folder")
        DesktopErrorLog.record(dir.toFile(), DesktopErrorLog.Stage.Startup, error)
        assertTrue(file.length() in 1L..DesktopErrorLog.LIMIT.toLong())
        val log = file.readText()
        assertTrue(log.contains("Startup") && log.contains("IllegalStateException"))
        for (value in listOf("secret-token", "40:ED", "private-folder")) assertFalse(log.contains(value))
        DesktopErrorLog.record(file, DesktopErrorLog.Stage.Application, error)
        assertEquals(log, file.readText())
    }
}
