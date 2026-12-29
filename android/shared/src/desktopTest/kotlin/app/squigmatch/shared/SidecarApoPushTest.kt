package app.squigmatch.shared

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * Push to Equalizer APO through the real engine, with a temp config folder and no outputs listed: the real APO folder, the
 * registry and ~/.squigmatch are never touched.
 */
class SidecarApoPushTest {
    private val dirs = mutableListOf<File>()
    private val bridges = mutableListOf<SidecarBridge>()

    @AfterEach fun cleanUp() {
        bridges.forEach { it.close() }
        dirs.forEach { it.deleteRecursively() }
    }

    /** The real sidecar with its APO folder and output list replaced; SQUIGMATCH_HOME is set before anything is imported. */
    private fun wrapper(repo: File) = """
import os, sys, tempfile
home = sys.argv[sys.argv.index('--home') + 1]
os.environ['SQUIGMATCH_HOME'] = home
tempfile.tempdir = home
sys.path.insert(0, r'${repo.path}')
from squigmatch import apo_outputs
from squigmatch import elevate
from squigmatch_mobile import bridge, sidecar
from squigmatch import apo_push
def declined(*a):     # never the real prompt: the user says no
    raise elevate.ElevationCancelled()
assert callable(elevate._run_elevated) and callable(apo_push._replace)
elevate._run_elevated = declined
real_replace = apo_push._replace
def replace(path, data, **kw):
    if os.path.exists(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'protected')) and path.name == 'config.txt':
        raise PermissionError(13, 'denied')
    real_replace(path, data, **kw)
apo_push._replace = replace
cfg = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'apo')
assert callable(bridge._find_apo_config_dir) and callable(apo_outputs.list_outputs) and bridge._APO_CONFIG_DIRS
bridge._APO_CONFIG_DIRS = (cfg,)
apo_outputs.list_outputs = lambda reader=None: []
sys.exit(sidecar.main())
"""

    private fun setup(): Pair<File, Engine> {
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/sidecar.py").exists() }
        assumeTrue(repo != null, "SKIPPED: the repo root with squigmatch_mobile/sidecar.py was not found")
        val python = runCatching { ProcessBuilder("py", "-3.10", "-c", "pass").start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue(python, "SKIPPED: Python 3.10 (py -3.10) is not available")
        val dir = Files.createTempDirectory("squigmatch-apo-push").toFile().also { dirs += it }
        val cfg = File(dir, "apo").apply { mkdirs() }
        File(dir, "wrapped_sidecar.py").writeText(wrapper(repo!!))
        val bridge = SidecarBridge(File(dir, "home").apply { mkdirs() }.path, workingDir = dir, module = "wrapped_sidecar").also { bridges += it }
        return cfg to Engine(bridge)
    }

    private val eq = """{"preamp":-2.0,"bands":[{"type":"PK","fc":1000,"gain":2.0,"q":1.0,"enabled":true}]}"""

    @Test fun aPushWritesTheProfileAndConfigAndAForeignFileIsAskedAboutFirst() {
        val (cfg, engine) = setup()
        File(cfg, "Mine.txt").writeText("Preamp: 0 dB\n")
        assertTrue(engine.apoDeskPreview(eq, "Mine").needsOverwrite)
        val refused = assertThrows(Engine.EngineError::class.java) { engine.apoDeskPush(eq, "Mine") }
        assertEquals("apo_foreign_file", engine.problemDetails(refused.message.orEmpty())?.code)
        assertEquals("Preamp: 0 dB\n", File(cfg, "Mine.txt").readText())
        engine.apoDeskPush(eq, "Mine", overwrite = true)
        assertTrue("1000" in File(cfg, "Mine.txt").readText())
        assertTrue("Include: Mine.txt" in File(cfg, "config.txt").readText())
    }

    @Test fun aRefusedWriteAsksAndADeclineAtWindowsChangesNothing() {
        val (cfg, engine) = setup()
        File(cfg.parentFile, "protected").writeText("")
        val first = engine.apoDeskPush(eq, "Mine")
        assertEquals("true", first.getValue("needs_admin").jsonPrimitive.content)
        assertTrue(cfg.list().orEmpty().isEmpty())
        val declined = assertThrows(Engine.EngineError::class.java) { engine.apoDeskPush(eq, "Mine", allowAdmin = true) }
        assertEquals("apo_admin_declined", engine.problemDetails(declined.message.orEmpty())?.code)
        assertTrue(cfg.list().orEmpty().isEmpty())
    }

    @Test fun aProfileIsRemovedOnlyWhileItIsStillTheOneShown() {
        val (cfg, engine) = setup()
        engine.apoDeskPush(eq, "Mine")
        val listed = engine.apoDeskStatus().getValue("assignments").jsonArray.single().jsonObject
        assertEquals("Mine.txt", listed.getValue("file").jsonPrimitive.content)
        val refused = assertThrows(Engine.EngineError::class.java) { engine.apoDeskRemove("", "other.txt") }
        assertEquals("apo_changed", engine.problemDetails(refused.message.orEmpty())?.code)
        assertTrue("Include: Mine.txt" in File(cfg, "config.txt").readText())
        engine.apoDeskRemove("", "Mine.txt")
        assertTrue("Mine.txt" !in File(cfg, "config.txt").readText())
    }
}
