package app.squigmatch.shared.ui.theme

import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The themes controller both apps use: the saved file, and the saved choice following a rename or delete. */
class ThemeControllerTest {
    @TempDir lateinit var dir: File

    private val settings = inMemoryPlatformServices().settings.appSettings()
    private val file get() = File(dir, "themes.json")

    private fun controller(fallback: String = "default") = ThemeController(ThemeStore(file), settings, fallback)

    /** The file exactly as the Android app has been writing it. */
    private fun writeOld() = file.writeText(
        """{"version":1,"themes":[{"name":"Old one","seed":"#1D4ED8","contrast":"high","mode":"dark","trueBlack":true,"variant":"standard","colourfulness":2},""" +
            """{"name":"Two","seed":"#E8467C","secondary":"#00A3A3","contrast":"standard","mode":"system","trueBlack":false,"variant":"mono"}]}""",
    )

    private fun choose(id: String) = settings.update { it.copy(themeId = id, themeChosen = true) }

    @Test fun anOldThemeFileLoadsUnchanged() {
        writeOld()
        val state = controller().state.value
        assertEquals(listOf("Old one", "Two"), state.custom.map { it.name })
        assertEquals(ThemeSpec("Old one", "#1D4ED8", contrast = "high", mode = "dark", trueBlack = true, level = 2), state.custom[0])
        assertEquals("#00A3A3", state.custom[1].secondary)
        assertTrue(state.presets.any { it.id == "ocean" }, "the built-in presets are read")
        assertEquals(null, state.message)
        assertEquals("Old one", state.find("custom:Old one")?.name)
    }

    @Test fun renamingTheChosenThemeMovesTheChoiceWithIt() {
        writeOld(); choose("custom:Two")
        val c = controller()
        assertTrue(c.rename("Two", " Three "))
        assertEquals("custom:Three", settings.settings.value.themeId)
        assertEquals(listOf("Old one", "Three"), ThemeStore(file).load().themes.map { it.name })
        assertFalse(c.rename("Three", "old ONE"), "a taken name is refused")
        assertEquals("custom:Three", settings.settings.value.themeId)
    }

    @Test fun renamingAnotherThemeLeavesTheChoice() {
        writeOld(); choose("forest")
        assertTrue(controller().rename("Two", "Three"))
        assertEquals("forest", settings.settings.value.themeId)
    }

    @Test fun deletingTheChosenThemeFallsBack() {
        writeOld(); choose("custom:Two")
        val c = controller("ocean")
        assertEquals("ocean", c.fallbackId)
        assertTrue(c.delete("Two"))
        assertEquals("ocean", settings.settings.value.themeId)
        assertEquals(listOf("Old one"), c.state.value.custom.map { it.name })
    }

    @Test fun aRefusedSaveKeepsTheChoiceAndSaysSo() {
        writeOld(); choose("custom:Two")
        val c = controller()
        File(dir, "themes.json.tmp").mkdirs()   // the temporary file cannot be written
        assertFalse(c.delete("Two"))
        assertEquals("custom:Two", settings.settings.value.themeId)
        assertEquals("The theme could not be saved.", c.state.value.message)
        c.dismissMessage()
        assertEquals(null, c.state.value.message)
    }

    @Test fun savingOverTheChosenThemeInOtherCapitalsMovesTheChoice() {
        writeOld(); choose("custom:Two")
        val c = controller()
        assertTrue(c.saveAs("two", ThemeSpec("x", "#000000"), replace = true))
        assertEquals("custom:two", settings.settings.value.themeId)
        assertEquals("#000000", c.state.value.find(settings.settings.value.themeId)?.seed)
        assertTrue(c.saveAs("Another", ThemeSpec("x", "#000000"), replace = false))
        assertEquals("custom:two", settings.settings.value.themeId)
        assertFalse(c.saveAs("ANOTHER", ThemeSpec("x", "#FFFFFF"), replace = false), "not replaced unasked")
        assertEquals("#000000", c.state.value.find("custom:Another")?.seed)
    }

    @Test fun aDuplicateTakesItsNameFromTheFileAsItIsNow() {
        writeOld()
        val c = controller()
        assertEquals("Two copy", c.duplicate("Two", ThemeSpec("x", "#000000")))
        assertEquals("Two copy 2", c.duplicate("Two", ThemeSpec("x", "#000000")))
    }

    @Test fun aNewThemeGetsAFreeName() {
        val themes = listOf(ThemeSpec("My theme", "#000000"), ThemeSpec("my theme 2", "#000000"))
        assertEquals("My theme", ThemeLibrary.freeName(emptyList(), "My theme"))
        assertEquals("My theme 3", ThemeLibrary.freeName(themes, "My theme"))
    }
}
