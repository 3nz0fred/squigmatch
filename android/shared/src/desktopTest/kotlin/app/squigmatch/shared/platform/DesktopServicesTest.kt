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
