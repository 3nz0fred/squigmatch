package app.squigmatch.android.ui

import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The app's theme setting drives the design system: colour theme, mode (Dark, Black, Light) and material (Flat, Glass). */
class SmAppearanceTest {
    private val forest = ThemeSpec(name = "Forest", seed = "#2E8B57", id = "forest", level = 2)

    @Test fun theChosenThemeIsUsed() {
        assertEquals(forest, smAppearance(forest, dark = true, black = false, glass = false).spec)
    }

    @Test fun noThemeFallsBackToTheDefaultSlate() {
        val a = smAppearance(null, dark = true, black = false, glass = false)
        assertEquals("default", a.spec.id)
        assertEquals("#415F91", a.spec.seed)
    }

    @Test fun modeFollowsDarkAndBlack() {
        assertEquals(SmMode.Dark, smAppearance(forest, dark = true, black = false, glass = false).mode)
        assertEquals(SmMode.Black, smAppearance(forest, dark = true, black = true, glass = false).mode)
        assertEquals(SmMode.Light, smAppearance(forest, dark = false, black = false, glass = false).mode)
    }

    @Test fun glassStyleGivesTheGlassMaterial() {
        assertEquals(SmMaterial.Glass, smAppearance(forest, dark = true, black = false, glass = true).material)
        assertEquals(SmMaterial.Flat, smAppearance(forest, dark = true, black = false, glass = false).material)
    }

    @Test fun theWallpaperColourBecomesTheSeedWhenMaterialYouIsOn() {
        val a = smAppearance(forest, dark = true, black = false, glass = false, wallpaperPrimary = 0xFF336699.toInt())
        assertEquals("#336699", a.spec.seed)
    }
}
