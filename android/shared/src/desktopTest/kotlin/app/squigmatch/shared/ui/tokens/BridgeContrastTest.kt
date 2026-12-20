package app.squigmatch.shared.ui.tokens

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The Material seam ([SmTokens.bridge]) must keep every text/surface pair of the Material roles legible: every preset theme (and
 * Amber) x Dark, Black, Light x Flat, Glass. Pairs: each `on...` role on its container, the text-used roles (primary, secondary,
 * tertiary, error) on every surface and box they sit on, body and muted text on every container role, and the snackbar.
 */
class BridgeContrastTest {
    private val specs = ThemeSpecs.presets(readBundledText("themes.json")) + ThemeSpec(name = "Amber", seed = "#E8A317", id = "amber", level = 1)

    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)
    private fun ratio(a: Color, b: Color) = ThemeRules.contrast(hex(a), hex(b))

    @Test fun everyTextPairTheBridgeProducesIsLegibleInEveryModeMaterialAndTheme() {
        val failures = mutableListOf<String>()
        var checked = 0
        for (spec in specs) for (mode in SmMode.entries) for (material in SmMaterial.entries) {
            val s: ColorScheme = SmTokens.of(spec, mode, material).bridge(darkColorScheme())
            val label = "${spec.id}/$mode/$material"
            fun need(name: String, fg: Color, bg: Color, min: Double = 4.5) {
                checked++
                val r = ratio(fg, bg)
                if (r < min) failures += "$label $name %.2f".format(r)
            }
            // on-colour roles on their containers
            need("onPrimary/primary", s.onPrimary, s.primary); need("onSecondary/secondary", s.onSecondary, s.secondary)
            need("onTertiary/tertiary", s.onTertiary, s.tertiary); need("onError/error", s.onError, s.error)
            need("onPrimaryContainer", s.onPrimaryContainer, s.primaryContainer); need("onSecondaryContainer", s.onSecondaryContainer, s.secondaryContainer)
            need("onTertiaryContainer", s.onTertiaryContainer, s.tertiaryContainer); need("onErrorContainer", s.onErrorContainer, s.errorContainer)
            need("inverseOnSurface/inverseSurface", s.inverseOnSurface, s.inverseSurface); need("inversePrimary/inverseSurface", s.inversePrimary, s.inverseSurface)
            // body and muted text on every surface
            val surfaces = listOf(
                "background" to s.background, "surface" to s.surface, "lowest" to s.surfaceContainerLowest, "low" to s.surfaceContainerLow,
                "container" to s.surfaceContainer, "high" to s.surfaceContainerHigh, "highest" to s.surfaceContainerHighest, "variant" to s.surfaceVariant,
            )
            for ((n, bg) in surfaces) { need("onSurface/$n", s.onSurface, bg); need("onSurfaceVariant/$n", s.onSurfaceVariant, bg) }
            // roles used as text (and Button text) on the surfaces and the boxes
            val boxes = listOf("tertiaryContainer" to s.tertiaryContainer, "errorContainer" to s.errorContainer)
            for ((n, bg) in surfaces + boxes) { need("primary/$n", s.primary, bg); need("error/$n", s.error, bg) }
            for ((n, bg) in surfaces + boxes) need("tertiary/$n", s.tertiary, bg)
            // the Editor's selected band row: secondaryContainer at 40% over the panel it sits on, with the body and muted text drawn on it
            for ((n, under) in listOf("surface" to s.surface, "background" to s.background, "high" to s.surfaceContainerHigh)) {
                val row = s.secondaryContainer.copy(alpha = 0.4f).compositeOver(under)
                need("onSurface/selectedRow over $n", s.onSurface, row); need("onSurfaceVariant/selectedRow over $n", s.onSurfaceVariant, row)
            }
            // Glass, built from the palette's own inputs (not from the bridge): a pane is the tint (the panel colour at the glass alpha)
            // over each backdrop, the window and every wash alone and all washes together. Every text role must read on every such pane.
            if (material == SmMaterial.Glass) {
                val pal = SmPalette.build(spec, mode, material)
                fun col(h: String) = Color(0xFF000000.toInt() or h.removePrefix("#").toInt(16))
                fun wash(a: SmAlpha) = col(a.hex).copy(alpha = a.alpha.toFloat())
                val window = col(pal.bg)
                val washes = listOf(wash(pal.washA), wash(pal.washB), wash(pal.washC))
                val backdrops = listOf(window) + washes.map { it.compositeOver(window) } + washes.fold(window) { under, w -> w.compositeOver(under) }
                val tint = pal.glassFill.alpha.toFloat()
                var panes = 0
                for (back in backdrops) for ((cn, container) in listOf("low" to s.surfaceContainerLow, "high" to s.surfaceContainerHigh, "highest" to s.surfaceContainerHighest)) {
                    val pane = container.copy(alpha = tint).compositeOver(back)
                    panes++
                    for ((rn, fg) in listOf("onSurface" to s.onSurface, "onSurfaceVariant" to s.onSurfaceVariant, "primary" to s.primary, "error" to s.error, "tertiary" to s.tertiary)) need("glass $rn/$cn", fg, pane)
                }
                assertEquals(5 * 3, panes, "$label every backdrop and container was checked")
            }
            // every card role is distinct from the window colour
            assertTrue(listOf(s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest).all { it != s.background }, "$label card roles show on the window")
        }
        assertTrue(checked > 2000, "the pairs were checked: $checked")
        assertEquals(emptyList<String>(), failures.take(20), "${failures.size} failing pairs")
    }
}
