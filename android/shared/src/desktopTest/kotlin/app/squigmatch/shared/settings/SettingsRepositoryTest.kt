package app.squigmatch.shared.settings

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.platform.InMemorySettingsStore
import app.squigmatch.shared.platform.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The app settings keep the keys and types of the SharedPreferences file "squigmatch_settings" the Android app has always used. */
class SettingsRepositoryTest {
    @TempDir lateinit var dir: File

    /** Counts what is written, so a change can be shown to write only its own key. */
    private class Counting(val inner: InMemorySettingsStore = InMemorySettingsStore()) : SettingsStore by inner {
        val writes = mutableListOf<String>()
        override fun putString(key: String, value: String?) { writes += key; inner.putString(key, value) }
        override fun putBoolean(key: String, value: Boolean?) { writes += key; inner.putBoolean(key, value) }
        override fun putInt(key: String, value: Int?) { writes += key; inner.putInt(key, value) }
    }

    @Test fun everyKeyTheAndroidAppWroteIsRead() {
        val s = InMemorySettingsStore().apply {
            putString("theme", "black"); putBoolean("dynamic_colour", false); putString("theme_id", "custom:Mine"); putString("style", "glass")
            putString("update_channel", "beta"); putBoolean("check_updates_on_start", false)
            putString("default_tab", "headphone"); putBoolean("default_smooth", false); putInt("default_bands", 15)
            putString("default_device", "Generic"); putBoolean("default_max_out", true); putBoolean("default_shelves", false); putBoolean("default_layer", false)
        }
        val a = SettingsRepository(s).settings.value
        assertEquals("black", a.theme); assertFalse(a.dynamicColour); assertEquals("custom:Mine", a.themeId); assertEquals("glass", a.style)
        assertEquals("beta", a.updateChannel); assertFalse(a.checkUpdatesOnStart)
        assertEquals(Defaults("headphone", false, 15, "Generic", true, false, false), a.defaults)
    }

    @Test fun anEmptyStoreGivesTheSameDefaultsAsBefore() {
        val a = SettingsRepository(InMemorySettingsStore()).settings.value
        assertEquals(AppSettings(), a)
        assertEquals(Defaults(), a.defaults)
    }

    @Test fun aDamagedValueFallsBackToItsOwnDefaultOnly() {
        val s = InMemorySettingsStore().apply {
            putString("theme", "neon"); putInt("default_bands", 500); putString("default_tab", "tablet")
            putString("profiles", "not json"); putString("update_channel", "beta")
        }
        val a = SettingsRepository(s).settings.value
        assertEquals("system", a.theme)
        assertNull(a.defaults.bands); assertNull(a.defaults.tab)
        assertTrue(a.profiles.isEmpty())
        assertEquals("beta", a.updateChannel)
    }

    @Test fun aFailedSaveStillHandsEveryChangedKeyToTheStore() {
        val inner = InMemorySettingsStore()
        val failing = object : SettingsStore by inner {
            override fun putString(key: String, value: String?) { inner.putString(key, value); throw java.io.IOException("locked $key") }
        }
        val repo = SettingsRepository(failing)
        val e = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) {
            repo.update { it.copy(theme = "dark", themeId = "forest", style = "glass", checkUpdatesOnStart = false) }
        }
        assertEquals("locked theme", e.message)
        assertEquals("forest", inner.getString("theme_id"))
        assertEquals("glass", inner.getString("style"))
        assertEquals(false, inner.getBoolean("check_updates_on_start"))
    }

    @Test fun aChangeWritesOnlyTheKeysItChanged() {
        val s = Counting()
        val repo = SettingsRepository(s)
        repo.update { it.copy(defaults = it.defaults.copy(bands = 12)) }
        assertEquals(listOf("default_bands"), s.writes)
        repo.update { it.copy(defaults = it.defaults.copy(bands = 12)) }
        assertEquals(listOf("default_bands"), s.writes, "no change, no write")
    }

    @Test fun aNullDefaultRemovesItsKeySoTheEngineKeepsItsOwn() {
        val s = InMemorySettingsStore().apply { putInt("default_bands", 12) }
        val repo = SettingsRepository(s)
        repo.update { it.copy(defaults = it.defaults.copy(bands = null)) }
        assertFalse(s.contains("default_bands"))
    }

    @Test fun profilesRoundTripThroughTheStoreWithTheirTargetCurve() {
        val s = InMemorySettingsStore()
        val p = Profile(id = 9, name = "Night", bands = 12, targetCurve = CurveRef("Harman IE 2019", rig = "711"), smoothing = false)
        SettingsRepository(s).update { it.copy(profiles = listOf(p)) }
        assertEquals(listOf(p), SettingsRepository(s).settings.value.profiles)
    }

    @Test fun theDesktopStoreKeepsTheSettingsBetweenRuns() {
        val file = File(dir, "settings.json")
        val files = DesktopSettingsFiles(file)
        SettingsRepository(files.open(SettingsRepository.PREFS)).update { it.copy(theme = "dark", defaults = it.defaults.copy(bands = 20, smooth = true)) }
        val again = SettingsRepository(DesktopSettingsFiles(file).open(SettingsRepository.PREFS)).settings.value
        assertEquals("dark", again.theme); assertEquals(20, again.defaults.bands); assertEquals(true, again.defaults.smooth)
        assertTrue("squigmatch_settings" in file.readText(), "stored under the store name Android uses")
    }

    @Test fun theStoreNameIsTheAndroidFileName() {
        assertEquals("squigmatch_settings", SettingsRepository.PREFS)
    }
}
