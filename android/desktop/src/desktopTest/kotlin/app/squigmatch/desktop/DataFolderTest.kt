package app.squigmatch.desktop

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** Which folder the app uses, and what happens to it when another version used it before. */
class DataFolderTest {
    private val root = Files.createTempDirectory("squigmatch-test-folder").toFile()
    private val home = File(root, "home").apply { mkdirs() }
    private val trial = File(root, "trial").apply { mkdirs() }
    private val said = mutableListOf<String>()
    private var asked = 0

    @AfterEach fun cleanUp() { root.deleteRecursively() }

    private fun put(dir: File, name: String, text: String) = File(dir, name).apply { parentFile.mkdirs(); writeText(text) }
    private fun files(dir: File) = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
    private fun open(app: String, from: File? = null, yes: Boolean = true) =
        prepareDataFolder(home, app, from, { said += it }, { asked++; yes })
    private fun choose(property: String? = null, env: String? = null, packaged: Boolean = true) =
        chooseDataFolder(property, env, packaged, "A", "U", "T")

    @Test fun theOrderOfTheFolders() {
        assertEquals(DataFolder(File("P")), choose("P", "E"))
        assertEquals(DataFolder(File("E")), choose(" ", "E"))
        assertEquals(DataFolder(File("A", "SquigMatch"), File("A", "SquigMatch-desktop-trial"), File("U", ".squigmatch")), choose())
        assertEquals(DataFolder(File("P")), choose("P", packaged = false))
        assertEquals(DataFolder(File("T", "SquigMatch-dev")), choose(packaged = false))
        assertEquals(File("U", "SquigMatch"), chooseDataFolder(null, null, true, null, "U", "T").dir)
    }

    @Test fun aNewFolderIsMarkedAndTheSameVersionLeavesItAlone() {
        assertTrue(open("9.2.0"))
        put(home, "presets.json", "mine")
        val before = files(home)
        assertTrue(open("9.2.0"))
        assertEquals(before, files(home))
        assertEquals(setOf("data-folder.json", "presets.json"), before.keys)
    }

    @Test fun anUpdateCopiesTheUsersFilesFirst() {
        open("9.2.0")
        put(home, "presets.json", "mine"); put(home, "device-slots/a.json", "slots"); put(home, "index_v9_iem.json", "big")
        val before = files(home) - "data-folder.json"
        assertTrue(open("9.3.0"))
        val after = files(home)
        assertEquals(before, after.filterKeys { it in before })
        assertEquals("mine", after["backups/9.2.0/presets.json"])
        assertEquals("slots", after["backups/9.2.0/device-slots/a.json"])
        assertNull(after["backups/9.2.0/index_v9_iem.json"])
    }

    @Test fun anOlderVersionOpensTheSameFormatAndKeepsACopyToo() {
        open("9.3.0"); put(home, "presets.json", "newer")
        assertTrue(open("9.2.0"))
        assertEquals("newer", files(home)["backups/9.3.0/presets.json"])
        assertTrue(said.isEmpty())
    }

    @Test fun aNewerFormatIsRefusedAndNothingChanges() {
        put(home, "data-folder.json", """{"format":${DATA_FORMAT + 1},"app":"10.0.0","more":[1]}"""); put(home, "presets.json", "x")
        val before = files(home)
        assertFalse(open("9.2.0", trial))
        assertEquals(before, files(home))
        assertTrue("10.0.0" in said.single() && "9.2.0" in said.single(), said.toString())
        assertEquals(0, asked)
    }

    @Test fun anUnmarkedOrDamagedFolderIsCopiedBeforeUse() {
        put(home, "ui.json", "qt")
        assertTrue(open("9.2.0"))
        assertEquals("qt", files(home)["backups/unknown/ui.json"])
        put(home, "data-folder.json", "{oops"); put(home, "ui.json", "later")
        assertTrue(open("9.2.0"))
        assertEquals("qt", files(home)["backups/unknown/ui.json"])
        assertEquals("later", files(home)["backups/unknown-2/ui.json"])
    }

    @Test fun aVersionNameFromTheFileCannotLeaveTheBackupsFolder() {
        put(home, "data-folder.json", """{"format":1,"app":"../../out"}"""); put(home, "presets.json", "x")
        assertTrue(open("9.2.0"))
        assertEquals(1, File(home, "backups").listFiles()!!.size)
        assertEquals(setOf("home", "trial"), root.list()!!.toSet())
    }

    @Test fun rotationPreservesUnmanagedFoldersAndImportHistory() {
        val personal = put(home, "backups/personal/notes.txt", "mine")
        val legacy = put(home, "backups/9.1.3/settings.json", "{}")
        val record = put(home, "qt-import.json", """{"version":1,"done":["lists"]}""")
        listOf(personal, legacy).forEach { it.parentFile.setLastModified(1000L) }
        backUp(home, "1")
        val extra = put(home, "backups/1/archive/notes.txt", "keep")
        File(home, "backups/1").setLastModified(2000L)
        for (i in 2..5) backUp(home, "$i")
        assertEquals("mine", personal.readText())
        assertEquals("{}", legacy.readText())
        assertEquals("keep", extra.readText())
        assertEquals(record.readText(), File(home, "backups/5/qt-import.json").readText())
    }

    @Test fun trialRestoreRequestsCannotReplaceCurrentSettingsOnSecondLaunch() {
        val settings = put(home, "settings.json", """{"mine":true}""")
        put(trial, "presets.json", "[]")
        put(trial, ".restore-pending/settings.json", "{}")
        put(trial, ".restore-applying/settings.json", "{}")
        put(trial, "updates/previous.exe", "old")
        val before = files(trial)
        assertTrue(open("1", trial))
        assertTrue(open("1", trial))
        assertEquals("""{"mine":true}""", settings.readText())
        assertFalse(pendingRestore(home))
        assertFalse(File(home, "updates/previous.exe").exists())
        assertEquals("[]", File(home, "presets.json").readText())
        assertEquals(before, files(trial))
    }

    @Test fun onlyTheNewestCopiesAreKept() {
        put(home, "presets.json", "x")
        listOf("1", "2", "3", "4", "5").forEach { open(it); Thread.sleep(30) }
        assertEquals(setOf("2", "3", "4"), File(home, "backups").list()!!.toSet())
    }

    @Test fun aFailedCopyIsTriedAgainNextTime() {
        open("9.2.0"); put(home, "presets.json", "mine"); val block = put(home, "backups", "a file in the way")
        assertTrue(open("9.3.0"))
        block.delete()
        assertTrue(open("9.3.0"))
        assertEquals("mine", files(home)["backups/9.2.0/presets.json"])
    }

    @Test fun trialDataIsCopiedOnceAndStaysWhereItIs() {
        put(trial, "eq_history.json", "h"); put(trial, "measurements/a.txt", "m"); put(trial, "window.lock", "")
        val before = files(trial)
        assertTrue(open("9.2.0", trial))
        assertEquals(before, files(trial))
        assertEquals(setOf("eq_history.json", "measurements/a.txt", "data-folder.json"), files(home).keys)
        open("9.2.0", trial); open("9.3.0", trial)
        assertEquals(1, asked)
    }

    @Test fun trialDataIsNotCopiedWithoutAYesAndNeverReplacesAFile() {
        put(trial, "eq_history.json", "h"); put(trial, "presets.json", "theirs")
        assertTrue(open("9.2.0", trial, yes = false))
        assertEquals(setOf("data-folder.json"), files(home).keys)
        open("9.2.0", trial); assertEquals(1, asked)
        File(home, "data-folder.json").delete(); put(home, "presets.json", "mine")
        open("9.2.0", trial)
        assertEquals("mine", files(home)["presets.json"]); assertEquals("h", files(home)["eq_history.json"])
    }

    @Test fun anEmptyTrialFolderIsNotOffered() {
        open("9.2.0", trial)
        assertEquals(0, asked)
    }

    @Test fun restoreRunsOnlyOnReopenAndSavesTheLatestEdits() {
        open("1")
        put(home, "settings.json", """{"old":true}""")
        put(home, "device-slots/a.json", "[]")
        open("2")
        val settings = put(home, "settings.json", "{}")
        val other = put(home, "presets.json", "[]")
        val slots = put(home, "device-slots/a.json", "[1]")
        val device = put(home, "device-backups/a.json", "[2]")
        queueRestore(home, restoreChoices(home).single())
        assertEquals("{}", settings.readText())
        settings.writeText("""{"last":true}""")
        assertTrue(open("2"))
        assertEquals("""{"old":true}""", settings.readText())
        assertEquals("[]", other.readText())
        assertEquals("[]", slots.readText())
        assertEquals("[2]", device.readText())
        assertFalse(pendingRestore(home))
        queueRestore(home, restoreChoices(home).single { it.name.startsWith("before-restore") })
        assertTrue(open("2"))
        assertEquals("""{"last":true}""", settings.readText())
        assertEquals("[1]", slots.readText())
    }

    @Test fun cancelAndInvalidBackupsLeaveTheLiveFilesAlone() {
        open("1")
        val live = put(home, "settings.json", "{}")
        val backup = put(home, "backups/old/settings.json", "{}")
        put(home, "backups/.part/settings.json", "{}")
        queueRestore(home, restoreChoices(home).single())
        cancelRestore(home)
        live.writeText("[1]")
        assertTrue(open("1"))
        assertEquals("[1]", live.readText())
        backup.writeText("{")
        assertTrue(runCatching { queueRestore(home, backup.parentFile) }.isFailure)
        assertTrue(runCatching { queueRestore(home, home) }.isFailure)
        assertFalse(pendingRestore(home))
    }

    @Test fun restoreChecksTheRecordedFileListBeforeQueuing() {
        open("1")
        val live = put(home, "settings.json", "{}")
        put(home, "device-slots/a.json", "[]")
        backUp(home, "1")
        val source = restoreChoices(home).single()
        live.writeText("[1]")
        val extra = put(source, "presets.json", "[]")
        assertTrue(runCatching { queueRestore(home, source) }.isFailure)
        assertTrue(extra.delete())
        assertTrue(File(source, "device-slots/a.json").delete())
        assertTrue(runCatching { queueRestore(home, source) }.isFailure)
        assertFalse(pendingRestore(home))
        assertEquals("[1]", live.readText())
    }

    @Test fun incompleteStagedRestoreDoesNotReplaceLiveData() {
        open("1")
        val live = put(home, "settings.json", "{}")
        put(home, "presets.json", "[]")
        backUp(home, "1")
        queueRestore(home, restoreChoices(home).single())
        live.writeText("[1]")
        assertTrue(File(home, ".restore-pending/presets.json").delete())
        assertTrue(open("1"))
        assertEquals("[1]", live.readText())
        assertTrue(pendingRestore(home))
        cancelRestore(home)
        assertFalse(pendingRestore(home))
    }

    @Test fun restoreSurvivesRotationAndAFileBlockedDuringReplacement() {
        open("1")
        val live = put(home, "settings.json", "{}")
        val slot = put(home, "device-slots/a.json", "[]")
        for (i in 1..3) {
            live.writeText("[$i]")
            backUp(home, "$i")
            File(home, "backups/$i").setLastModified(i * 1000L)
        }
        live.writeText("{}")
        val oldest = restoreChoices(home).last()
        oldest.setLastModified(1000L)
        queueRestore(home, oldest)
        assertTrue(slot.delete() && slot.parentFile.delete())
        val block = put(home, "device-slots", "blocked")
        assertFalse(open("1"))
        assertFalse(oldest.exists())
        block.delete()
        assertTrue(open("1"))
        assertEquals("[1]", live.readText())
        assertEquals(3, restoreChoices(home).size)
        assertEquals("{}", File(home, "backups/before-restore-1/settings.json").readText())
    }
}
