package app.squigmatch.android.platform

import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.SaveResult

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An in-memory SharedPreferences that keeps native types, as the real one does. */
class FakePrefs(val map: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(k: String, d: String?): String? = if (k in map) map[k] as String? else d
    override fun getStringSet(k: String, d: MutableSet<String>?): MutableSet<String>? = d
    override fun getInt(k: String, d: Int): Int = if (k in map) map[k] as Int else d
    override fun getLong(k: String, d: Long): Long = if (k in map) map[k] as Long else d
    override fun getFloat(k: String, d: Float): Float = if (k in map) map[k] as Float else d
    override fun getBoolean(k: String, d: Boolean): Boolean = if (k in map) map[k] as Boolean else d
    override fun contains(k: String) = k in map
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        val removed = mutableSetOf<String>()
        override fun putString(k: String, v: String?) = apply { pending[k] = v }
        override fun putStringSet(k: String, v: MutableSet<String>?) = apply { pending[k] = v }
        override fun putInt(k: String, v: Int) = apply { pending[k] = v }
        override fun putLong(k: String, v: Long) = apply { pending[k] = v }
        override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
        override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
        override fun remove(k: String) = apply { removed += k }
        override fun clear() = apply { map.clear() }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { removed.forEach { map.remove(it) }; map.putAll(pending) }
    }
}

class AndroidServicesTest {
    @Test
    fun fileAndKeyNamesAreUnchanged() {
        assertEquals(
            listOf("squigmatch_settings", "squigmatch_ui", "device_eq", "eq_hints"),
            listOf(PrefFiles.SETTINGS, PrefFiles.UI, PrefFiles.DEVICE_EQ, PrefFiles.EQ_HINTS),
        )
        assertEquals(
            listOf(
                "theme", "dynamic_colour", "theme_id", "style", "update_channel", "check_updates_on_start", "default_tab",
                "default_smooth", "default_bands", "default_device", "default_max_out", "default_shelves", "default_layer", "profiles",
            ),
            PrefKeys.settings,
        )
        assertEquals(listOf("graph_colours", "show_all_usb", "show_bluetooth", "knob_gesture"),
            listOf(PrefKeys.GRAPH_COLOURS, PrefKeys.SHOW_ALL_USB, PrefKeys.SHOW_BLUETOOTH, PrefKeys.KNOB_GESTURE))
    }

    @Test
    fun opensTheNamedFileAndReadsLegacyValues() {
        val files = mutableMapOf<String, FakePrefs>()
        files[PrefFiles.SETTINGS] = FakePrefs(mutableMapOf("theme" to "black", "dynamic_colour" to false, "default_bands" to 12, "profiles" to "[]"))
        val s = AndroidSettingsFiles { files.getOrPut(it) { FakePrefs() } }.open(PrefFiles.SETTINGS)
        assertEquals("black", s.getString("theme"))
        assertEquals(false, s.getBoolean("dynamic_colour"))
        assertEquals(12, s.getInt("default_bands"))
        assertNull(s.getInt("default_tab"))
        assertEquals(setOf(PrefFiles.SETTINGS), files.keys)
    }

    @Test
    fun writesLandUnderTheSameKeysWithNativeTypes() {
        val p = FakePrefs()
        val s = AndroidSettingsStore(p)
        s.putString("theme", "dark"); s.putBoolean("show_bluetooth", true); s.putInt("default_bands", 8); s.putLong("l", 3L); s.putFloat("f", 2f)
        assertEquals(mapOf<String, Any?>("theme" to "dark", "show_bluetooth" to true, "default_bands" to 8, "l" to 3L, "f" to 2f), p.map)
        s.putInt("default_bands", null); s.remove("theme")
        assertFalse(p.contains("default_bands")); assertFalse(p.contains("theme"))
    }

    @Test
    fun wrongTypeReadsAsNull() {
        val s = AndroidSettingsStore(FakePrefs(mutableMapOf("a" to "x", "b" to 5)))
        assertNull(s.getInt("a")); assertNull(s.getString("b")); assertNull(s.getBoolean("b"))
    }

    private class FakeLauncher(val openUri: String?, val createUri: String?) : DocumentLauncher {
        var openMimes: List<String>? = null
        var created: Pair<String, String>? = null
        override suspend fun pickToOpen(mimeTypes: List<String>): String? { openMimes = mimeTypes; return openUri }
        override suspend fun pickToCreate(mimeType: String, suggestedName: String): String? { created = mimeType to suggestedName; return createUri }
    }

    private class FakeIo : DocumentIo {
        var written: ByteArray? = null
        override fun displayName(uri: String) = "IEM left.txt"
        override fun readBytes(uri: String) = "20 -1".encodeToByteArray()
        override fun writeBytes(uri: String, bytes: ByteArray) { written = bytes }
    }

    private val uri = "content://x/1"

    @Test
    fun pickerReadsAndWritesThroughTheLauncher() = runBlocking {
        val launcher = FakeLauncher(uri, uri); val io = FakeIo()
        val picker = AndroidFilePicker(launcher, io)
        val t = (picker.openText("Import", listOf("txt")) as OpenResult.Picked).value
        assertEquals("IEM left.txt", t.name); assertEquals("20 -1", t.text)
        assertEquals(listOf("text/plain", "*/*"), launcher.openMimes)
        assertEquals(SaveResult.Saved, picker.saveText("out.csv", "a,b", listOf("csv")))
        assertEquals("text/csv" to "out.csv", launcher.created)
        assertEquals("a,b", io.written!!.decodeToString())
    }

    @Test
    fun cancelledPickerIsCancelledNotFailed() = runBlocking {
        val picker = AndroidFilePicker(FakeLauncher(null, null), FakeIo())
        assertEquals(OpenResult.Cancelled, picker.openBytes("x")); assertEquals(SaveResult.Cancelled, picker.saveText("a.txt", "t"))
    }

    @Test
    fun aReadOrWriteThatFailsIsFailedWithItsMessage() = runBlocking {
        val bad = object : DocumentIo {
            override fun displayName(uri: String) = "a.txt"
            override fun readBytes(uri: String): ByteArray = throw java.io.IOException("disk gone")
            override fun writeBytes(uri: String, bytes: ByteArray) = throw java.io.IOException("read-only")
        }
        val picker = AndroidFilePicker(FakeLauncher(uri, uri), bad)
        assertEquals(OpenResult.Failed("disk gone"), picker.openText("x"))
        assertEquals(SaveResult.Failed("read-only"), picker.saveText("a.txt", "t"))
    }

    @Test
    fun mimeMapping() {
        assertEquals("application/json", AndroidFilePicker.mimeFor("x.JSON", emptyList()))
        assertEquals("text/plain", AndroidFilePicker.mimeFor("noext", listOf(".txt")))
        assertEquals("application/octet-stream", AndroidFilePicker.mimeFor("x.bin", emptyList()))
    }
}
