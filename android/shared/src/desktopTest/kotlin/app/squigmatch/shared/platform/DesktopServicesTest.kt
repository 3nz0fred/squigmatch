package app.squigmatch.shared.platform

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.datatransfer.Clipboard as AwtClipboard
import java.io.File
import java.net.URI

class DesktopServicesTest {
    @TempDir lateinit var dir: File

    @Test
    fun settingsRoundTripEveryType() {
        val f = File(dir, "home/settings.json")
        val s = DesktopSettingsFiles(f).open("squigmatch_settings")
        s.putString("theme", "dark"); s.putBoolean("dynamic_colour", false); s.putInt("default_bands", 12)
        s.putLong("big", 1L shl 40); s.putFloat("f", 1.5f)
        val again = DesktopSettingsFiles(f).open("squigmatch_settings")         // a fresh instance reads the file
        assertEquals("dark", again.getString("theme"))
        assertEquals(false, again.getBoolean("dynamic_colour"))
        assertEquals(12, again.getInt("default_bands"))
        assertEquals(1L shl 40, again.getLong("big"))
        assertEquals(1.5f, again.getFloat("f"))
        assertNull(again.getString("missing"))
        assertTrue(again.contains("theme"))
    }

    @Test
    fun aSecondDamagedFileDoesNotReplaceTheFirstCopy() {
        val f = File(dir, "settings.json")
        f.writeText("first damage"); DesktopSettingsFiles(f)
        f.writeText("second damage"); DesktopSettingsFiles(f)
        val copies = dir.listFiles()!!.filter { it.name.contains(".bad") }.map { it.readText() }.toSet()
        assertEquals(setOf("first damage", "second damage"), copies)
    }

    /** Held so that no one else may read or replace it (Windows). */
    private fun hold(f: File): java.nio.channels.FileChannel = java.nio.channels.FileChannel.open(
        f.toPath(), java.nio.file.StandardOpenOption.READ,
        com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE,
        com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE,
    )

    @Test
    fun aFileThatCannotBeReadIsNeverReplacedWithoutACopy() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val f = File(dir, "s.json")
        DesktopSettingsFiles(f).open("x").putString("keep", "me")
        val held = hold(f)
        val s = DesktopSettingsFiles(f).open("x")
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { s.putString("theme", "dark") }
        held.close()
        assertEquals("me", DesktopSettingsFiles(f).open("x").getString("keep"))
        s.putString("theme", "light")
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("s.json.bad") && "keep" in it.readText() }, "no copy of the unread file")
        assertEquals("light", DesktopSettingsFiles(f).open("x").getString("theme"))
    }

    @Test
    fun aSettingsSaveThatCannotFinishKeepsTheOldFile() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val f = File(dir, "s.json")
        DesktopSettingsFiles(f).open("x").putString("keep", "me")
        val s = DesktopSettingsFiles(f).open("x")
        val tmp = File(dir, "s.json.tmp").apply { writeText("") }
        // another program holds the new copy: it can be written, but not renamed
        java.nio.channels.FileChannel.open(tmp.toPath(), java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE).use {
            org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { s.putString("keep", "new") }
        }
        assertEquals("me", DesktopSettingsFiles(f).open("x").getString("keep"))
    }

    @Test
    fun storesAreSeparateAndRemoveWorks() {
        val files = DesktopSettingsFiles(File(dir, "s.json"))
        files.open("a").putString("k", "1"); files.open("b").putString("k", "2")
        assertEquals("1", files.open("a").getString("k")); assertEquals("2", files.open("b").getString("k"))
        files.open("a").remove("k"); files.open("b").putString("k", null)
        assertFalse(DesktopSettingsFiles(File(dir, "s.json")).open("a").contains("k"))
        assertFalse(DesktopSettingsFiles(File(dir, "s.json")).open("b").contains("k"))
    }

    @Test
    fun wrongTypeReadsAsNullNotAnError() {
        val s = DesktopSettingsFiles(File(dir, "s.json")).open("x")
        s.putString("t", "12"); s.putInt("n", 5)
        assertNull(s.getInt("t")); assertNull(s.getBoolean("n")); assertNull(s.getString("n"))
    }

    @Test
    fun damagedFileIsMovedAsideAndStartsEmpty() {
        val f = File(dir, "s.json").apply { writeText("{ not json") }
        val s = DesktopSettingsFiles(f).open("x")
        assertFalse(s.contains("a"))
        assertTrue(File(dir, "s.json.bad").exists())
        s.putString("a", "b")
        assertEquals("b", DesktopSettingsFiles(f).open("x").getString("a"))
    }

    @Test
    fun filePickerOpensAndSavesThroughTheChooser() = runBlocking {
        val src = File(dir, "IEM left.txt").apply { writeBytes(byteArrayOf(0x31, 0x20, 0x32)) }
        var seenExt: List<String>? = null
        val out = File(dir, "out.csv")
        val picker = DesktopFilePicker { save, _, name, ext ->
            seenExt = ext
            if (save) { assertEquals("a.csv", name); out } else src
        }
        val t = (picker.openText("Import", listOf(".TXT", "csv")) as OpenResult.Picked).value
        assertEquals("IEM left.txt", t.name); assertEquals("1 2", t.text); assertEquals(listOf("txt", "csv"), seenExt)
        assertArrayEquals(byteArrayOf(0x31, 0x20, 0x32), (picker.openBytes("x") as OpenResult.Picked).value.bytes)
        assertEquals(SaveResult.Saved, picker.saveText("a.csv", "x,y", listOf("csv")))
        assertEquals("x,y", out.readText())
    }

    @Test
    fun supportDumpReturnsSaveErrorsAndIgnoresCancel() = runBlocking {
        val blocked = DesktopFilePicker { _, _, _, _ -> dir }
        val cancel = DesktopFilePicker { _, _, _, _ -> null }
        assertTrue(!app.squigmatch.shared.device.ui.saveDump(blocked, "test").isNullOrBlank())
        assertNull(app.squigmatch.shared.device.ui.saveDump(cancel, "test"))
    }

    @Test
    fun multiplePickerContinuesAfterAMissingFile() = runBlocking {
        val picker = DesktopFilePicker(object : FileChooser {
            override fun choose(save: Boolean, title: String, suggestedName: String, extensions: List<String>): File? = null
            override fun chooseMany(title: String, extensions: List<String>) = listOf(
                File(dir, "first.txt").apply { writeText("first") }, File(dir, "missing.txt"),
                File(dir, "last.txt").apply { writeText("last") })
        })
        val results = picker.openTexts("Import", listOf("txt"))
        assertEquals("first", (results[0] as OpenResult.Picked).value.text)
        assertTrue((results[1] as OpenResult.Failed).message.contains("missing.txt"))
        assertEquals("last", (results[2] as OpenResult.Picked).value.text)
    }

    @Test
    fun cancelledPickerIsCancelledNotFailed() = runBlocking {
        val picker = DesktopFilePicker { _, _, _, _ -> null }
        assertEquals(OpenResult.Cancelled, picker.openText("x")); assertEquals(OpenResult.Cancelled, picker.openBytes("x"))
        assertEquals(SaveResult.Cancelled, picker.saveText("n", "t"))
    }

    @Test
    fun unreadableFileIsFailedNotACrash() = runBlocking {
        val picker = DesktopFilePicker { _, _, _, _ -> File(dir, "nope.txt") }
        assertTrue(picker.openText("x") is OpenResult.Failed)
    }

    @Test
    fun unwritableFileIsFailed() = runBlocking {
        val picker = DesktopFilePicker { _, _, _, _ -> File(dir, "no/such/dir/out.txt") }
        assertTrue(picker.saveText("out.txt", "t") is SaveResult.Failed)
    }

    @Test
    fun aFailedSaveNamesTheChosenFileAndSaysWhy() = runBlocking {
        suspend fun message(target: File) = (DesktopFilePicker { _, _, _, _ -> target }.saveText("s.txt", "t") as SaveResult.Failed).message
        assertEquals("The folder for out.txt could not be found.", message(File(dir, "no/such/dir/out.txt")))
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val locked = File(dir, "ro.json").apply { writeText("kept") }
        assertTrue(locked.setReadOnly())
        try {
            assertEquals("Windows did not allow writing ro.json. It may be read-only or open in another program.", message(locked))
        } finally { locked.setWritable(true) }
    }

    @Test
    fun aVeryLargeFileIsRefusedBeforeItIsRead() = runBlocking {
        val big = File(dir, "big.json")
        java.io.RandomAccessFile(big, "rw").use { it.setLength(33L * 1024 * 1024) }
        val picker = DesktopFilePicker { _, _, _, _ -> big }
        assertEquals(OpenResult.Failed("big.json is too large to import."), picker.openText("x"))
    }

    @Test
    fun aSaveThatCannotFinishKeepsTheOldFile() = runBlocking {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val out = File(dir, "out.txt").apply { writeText("old contents") }
        val picker = DesktopFilePicker { _, _, _, _ -> out }
        // held by another program: it may be written into, but not replaced
        java.nio.channels.FileChannel.open(out.toPath(), java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE).use {
            assertTrue(picker.saveText("out.txt", "new") is SaveResult.Failed)
        }
        assertEquals("old contents", out.readText())
        assertEquals(listOf("out.txt"), dir.list()!!.toList(), "no temporary file left behind")
        assertEquals(SaveResult.Saved, picker.saveText("out.txt", "new"))
        assertEquals("new", out.readText())
        assertEquals(listOf("out.txt"), dir.list()!!.toList())
    }

    @Test
    fun clipboardRoundTripAndShareCopies() {
        val awt = AwtClipboard("test")
        val c = DesktopClipboard { awt }
        assertNull(c.readText())
        c.copyText("label", "hello")
        assertEquals("hello", c.readText())
        assertEquals(ShareOutcome.CopiedInstead, DesktopSharer(c).shareText("t", "shared"))
        assertEquals("shared", c.readText())
    }

    @Test
    fun urlOpenerOnlyOpensWebAddresses() {
        val opened = mutableListOf<URI>()
        val o = DesktopUrlOpener { opened += it }
        assertTrue(o.open("https://github.com/3nz0fred/squigmatch"))
        assertFalse(o.open("file:///C:/Windows/notepad.exe")); assertFalse(o.open("not a url")); assertFalse(o.open("javascript:alert(1)"))
        assertEquals(1, opened.size)
        assertFalse(DesktopUrlOpener { error("boom") }.open("http://example.com"))
    }
}
