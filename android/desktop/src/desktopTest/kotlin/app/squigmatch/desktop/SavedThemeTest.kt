package app.squigmatch.desktop

import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.settings.SettingsRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Which theme the window opens with, over a real settings file. */
class SavedThemeTest {
    @TempDir lateinit var dir: File

    private fun open() = SettingsRepository(DesktopSettingsFiles(File(dir, "settings.json")).open(SettingsRepository.PREFS))

    private fun choose(themeId: String) {
        val repo = open()
        repo.update { it.withAppearance(Appearance.fromProperties().copy(spec = Appearance.spec(themeId))) }
    }

    @Test fun aFirstStartIsOcean() {
        assertEquals("ocean", startThemeId(open().settings.value))
    }

    @Test fun slateChosenOnAFreshInstallReopensAsSlate() {
        choose("default")
        assertEquals("default", startThemeId(open().settings.value))
    }

    @Test fun slateChosenAfterAnotherThemeReopensAsSlate() {
        choose("forest")
        assertEquals("forest", startThemeId(open().settings.value))
        choose("default")
        assertEquals("default", startThemeId(open().settings.value))
    }

    @Test fun aBlankSavedThemeIsOcean() {
        DesktopSettingsFiles(File(dir, "settings.json")).open(SettingsRepository.PREFS).putString("theme_id", "  ")
        assertEquals("ocean", startThemeId(open().settings.value))
    }
}
