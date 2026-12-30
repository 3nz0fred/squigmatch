package app.squigmatch.shared

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class SidecarBridgeBundledTest {
    @Test
    fun overridePropertyTakesPrecedenceWhenFileExists(@TempDir tmp: Path) {
        val exe = tmp.resolve("custom-sidecar.exe").toFile().apply { writeText("stub") }
        val found = SidecarBridge.findBundledSidecar(overrideProp = exe.absolutePath, resourcesDir = null, isWindows = true)
        assertEquals(exe.absolutePath, found?.absolutePath)
    }

    @Test
    fun resourcesDirResolvesSidecarExecutable(@TempDir tmp: Path) {
        val res = tmp.resolve("resources").toFile()
        val exe = File(File(res, "sidecar"), "squigmatch-sidecar.exe").apply { parentFile.mkdirs(); writeText("stub") }
        val found = SidecarBridge.findBundledSidecar(overrideProp = null, resourcesDir = res.absolutePath, isWindows = true)
        assertEquals(exe.absolutePath, found?.absolutePath)
    }

    @Test
    fun packagedAppWithoutItsEngineSaysSoAndNeverStartsPython(@TempDir tmp: Path) {
        val bridge = SidecarBridge(tmp.toString(), python = listOf("no-such-python"), packaged = true)
        bridge.use {
            val e = assertThrows(Engine.EngineError::class.java) { it.call("progress", listOf("iem")) }
            assertEquals("SquigMatch is incomplete. Please install it again.", e.message)
            assertEquals(null, it.lastProcess)
            assertEquals(true, tmp.resolve("error.log").toFile().readText().contains("WorkerStart"))
        }
    }

    @Test
    fun returnsNullWhenNoBundledSidecarExists(@TempDir tmp: Path) {
        assertNull(SidecarBridge.findBundledSidecar(overrideProp = null, resourcesDir = tmp.toFile().absolutePath, isWindows = true))
        assertNull(SidecarBridge.findBundledSidecar(overrideProp = tmp.resolve("missing.exe").toString(), resourcesDir = null, isWindows = true))
    }
}
