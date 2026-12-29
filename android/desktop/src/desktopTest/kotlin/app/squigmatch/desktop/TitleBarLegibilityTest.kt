package app.squigmatch.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.squigmatch.desktop.chrome.TitleBarInk
import app.squigmatch.shared.ui.theme.ThemeRandom
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTokens
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The title bar over Mica: the system backdrop shows the user's wallpaper through the transparent window, so the bar's
 * surface (the window colour at [TitleBarInk.SURFACE_ALPHA]) has to keep its text legible over any wallpaper. The worst
 * cases: white, black, a saturated orange and a saturated blue. Every theme in every mode.
 */
class TitleBarLegibilityTest {
    private val wallpapers = listOf(0xFFFFFFFF, 0xFF000000, 0xFFFF6A00, 0xFF0050FF).map { Color(it.toInt()) }

    private fun ratio(a: Color, b: Color): Double {
        val x = a.luminance().toDouble(); val y = b.luminance().toDouble()
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test fun titleBarInkIsLegibleOverAnyWallpaperInEveryThemeAndMode() = check(galleryThemes())

    @Test fun titleBarInkIsLegibleForTheUsersOwnThemes() {
        val random = kotlin.random.Random(20261223)
        var spec = ThemeSpec(name = "My theme", seed = "#0B79C4")
        check(List(200) { ThemeRandom.next(spec, random).also { spec = it.copy(name = "r$it") } })
    }

    private fun check(themes: List<ThemeSpec>) {
        val failures = mutableListOf<String>()
        for (spec in themes) for (mode in SmMode.entries) {
            val t = SmTokens.of(spec, mode, SmMaterial.Glass)
            for (wall in wallpapers) {
                val bar = t.bg.copy(alpha = TitleBarInk.SURFACE_ALPHA).compositeOver(wall)
                fun check(name: String, fg: Color, need: Double) {
                    val r = ratio(fg.compositeOver(bar), bar)
                    if (r < need) failures += "${spec.id ?: "${spec.seed} ${spec.variant}"}/$mode over #${(wall.value shr 32).toString(16)}: $name ${"%.2f".format(r)} < $need"
                }
                // enabled text: the selected tab, the brand, the muted tabs, the engine status
                check("text", t.tx, 4.5); check("muted text", t.tx2, 4.5); check("error dot", t.bad, 3.0)
                // icons and the disabled labels
                check("icon", t.tx2, 3.0); check("brand mark and selected underline", t.acText, 3.0)
                check("disabled text", t.tx2.copy(alpha = TitleBarInk.DISABLED_ALPHA), 3.0)
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} failures, e.g.\n" + failures.take(12).joinToString("\n"))
    }
}
