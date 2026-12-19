package app.squigmatch.android

import app.squigmatch.android.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.ThemeSpecs
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The colour and style files are copied from squigmatch/data into :shared's desktop resources at build time. */
class BundledTextTest {
    @Test fun bundledThemeAndStyleFilesLoadFromTheClasspath() {
        assertTrue(ThemeSpecs.presets(readBundledText("themes.json")).any { it.id == "ocean" })
        assertNotNull(StyleSpecs.parse(readBundledText("styles.json")))
    }
}
