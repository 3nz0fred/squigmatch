package app.squigmatch.shared.ui.theme

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Saving replaces themes.json in one step: a save that fails leaves the old file. */
class ThemeStoreSaveTest {
    @TempDir lateinit var dir: File

    private val a = ThemeSpec("Alpha", "#0B79C4")
    private val b = ThemeSpec("Beta", "#E03E52")

    @Test fun aSaveReplacesTheOldList() {
        val f = File(dir, "themes.json")
        val store = ThemeStore(f)
        assertTrue(store.save(listOf(a)))
        assertTrue(store.save(listOf(b)))
        assertEquals(listOf(b), ThemeStore(f).load().themes)
        assertFalse(File(dir, "themes.json.tmp").exists())
    }

    @Test fun aSaveThatCannotFinishKeepsTheOldFile() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val f = File(dir, "themes.json")
        assertTrue(ThemeStore(f).save(listOf(a)))
        val tmp = File(dir, "themes.json.tmp").apply { writeText("") }
        // another program holds the new copy: it can be written, but not renamed
        java.nio.channels.FileChannel.open(tmp.toPath(), java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE).use {
            assertFalse(ThemeStore(f).save(listOf(b)))
        }
        assertEquals(listOf(a), ThemeStore(f).load().themes)
    }
}
