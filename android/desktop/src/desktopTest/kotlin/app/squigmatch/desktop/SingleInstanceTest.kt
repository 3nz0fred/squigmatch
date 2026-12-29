package app.squigmatch.desktop

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** One window per home folder. */
class SingleInstanceTest {
    private val home = Files.createTempDirectory("squigmatch-home").toFile()

    @AfterEach fun cleanUp() { home.deleteRecursively() }

    @Test fun aSecondWindowOnTheSameHomeIsRefused() {
        val first = SingleInstance.acquire(home)
        assertNotNull(first)
        assertNull(SingleInstance.acquire(home))
        first!!.close()
        SingleInstance.acquire(home)!!.close()
    }

    @Test fun theFirstIsAskedToComeForward() {
        SingleInstance.acquire(home)!!.use { first ->
            assertFalse(first.showWasRequested())
            var polls = 0
            val answered = SingleInstance.askToShow(home, waitMs = 2_000) { if (++polls == 2) assertTrue(first.showWasRequested()) }
            assertTrue(answered)
            assertFalse(first.showWasRequested())
        }
    }

    @Test fun anUnusableFolderSaysSoInsteadOfAlreadyRunning() {
        val file = java.io.File(home, "not-a-folder").apply { writeText("x") }
        val said = mutableListOf<String>()
        assertNull(openHome(file, waitMs = 100) { said += it })
        assertTrue(said.single().contains("data folder") && "running" !in said.single(), said.toString())
        assertFalse(SingleInstance.askToShow(file, waitMs = 100))
    }

    @Test fun aHeldFolderReadsAsAlreadyRunning() {
        SingleInstance.acquire(home)!!.use {
            val said = mutableListOf<String>()
            assertNull(openHome(home, waitMs = 100) { said += it })
            assertEquals(listOf("SquigMatch is already running."), said)
        }
    }

    @Test fun anUnansweredRequestSaysSo() {
        SingleInstance.acquire(home)!!.use { first ->
            assertFalse(SingleInstance.askToShow(home, waitMs = 200))
            assertFalse(first.showWasRequested(), "a request given up on doesn't pop the window up later")
        }
    }
}
