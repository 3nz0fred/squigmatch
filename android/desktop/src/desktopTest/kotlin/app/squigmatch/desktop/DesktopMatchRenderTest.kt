package app.squigmatch.desktop

import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Renders the desktop window (title bar, tabs, the REAL shared Match screen in its wide layout over real view models with a canned
 * engine) at 1440 x 900, desktop density, for the IEMs and the Headphones tab, in Dark+Glass, Light+Flat and Black with a fit
 * result showing. The pictures go to .design/overhaul/phase3/ (git-ignored). An offscreen render has no Mica behind it.
 */
class DesktopMatchRenderTest {
    private val ocean = Appearance.spec("ocean")

    private fun appearance(mode: SmMode, material: SmMaterial) = Appearance(ocean, mode, material)

    @Test fun theDesktopWindowRendersBothTabsInDarkGlassLightFlatAndBlack() {
        val out = File("../../.design/overhaul/phase3").apply { mkdirs() }
        fun json(kind: String) = EngineJson.json.encodeToString(app.squigmatch.shared.EngineState.serializer(), fittedState(connected = null, kind = kind))
        val jobs = listOf(Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("light-flat", SmMode.Light, SmMaterial.Flat), Triple("black", SmMode.Black, SmMaterial.Flat))
        for ((name, mode, material) in jobs) for (kind in listOf("iem", "headphone")) {
            val png = renderMatchPng(json(kind), kind = kind, appearance = appearance(mode, material))
            File(out, "desktop-$name-${if (kind == "iem") "iem" else "headphones"}.png").writeBytes(png)
            val bmp = Bitmap.makeFromImage(Image.makeFromEncoded(png))
            assertEquals(1440, bmp.width); assertEquals(900, bmp.height)
            val colours = HashSet<Int>()
            for (x in 0 until 1440 step 6) for (y in 0 until 900 step 6) colours += bmp.getColor(x, y)
            assertTrue(colours.size > 100, "$name $kind drew something: ${colours.size} colours")
        }
    }
}
