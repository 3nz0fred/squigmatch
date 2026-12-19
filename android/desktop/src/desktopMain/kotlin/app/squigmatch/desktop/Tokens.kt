package app.squigmatch.desktop

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.Tonal
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs

private fun c(hex: String) = Color(0xFF000000.toInt() or hex.removePrefix("#").toInt(16))

/**
 * The Reference design 2 tokens: lifted, stepped dark surfaces (window, panel, control, hover), one signal colour, tinted
 * selection. Built from the shared theme roles (Tonal) the same way hybrid.html / match.html does it (dark, Ocean).
 */
data class Tokens(
    val bg: Color, val s1: Color, val s2: Color, val s3: Color,
    val tx: Color, val tx2: Color,
    val line: Color, val line2: Color, val line3: Color,
    val track: Color, val thumb: Color,
    val ac: Color, val onAc: Color, val acHover: Color, val acs: Color, val onAcs: Color, val acText: Color, val acGlow: Color,
    val ok: Color, val bad: Color, val shadow: Color,
    val washA: Color, val washB: Color, val washC: Color,
    val panelAlpha: Float,
    val roles: Map<String, String>,
) {
    fun scheme(): ColorScheme = darkColorScheme(
        primary = ac, onPrimary = onAc, secondaryContainer = acs, onSecondaryContainer = onAcs,
        surface = bg, background = bg, onSurface = tx, onSurfaceVariant = tx2,
        surfaceContainer = s2, surfaceContainerHighest = s3, outlineVariant = line2, error = bad,
    )

    companion object {
        private fun mix(a: String, b: String, t: Double) = Tonal.mix(a, b, t)
        private fun onColour(bg: String): String = if (Tonal.contrast(bg, "#000000") >= Tonal.contrast(bg, "#FFFFFF")) "#111111" else "#FFFFFF"
        private fun withAlpha(col: Color, a: Float) = col.copy(alpha = a)

        /** The shared theme spec of a preset (Ocean when the id is unknown). */
        fun spec(themeId: String = "ocean"): ThemeSpec = ThemeSpecs.presets(readBundledText("themes.json")).firstOrNull { it.id == themeId }
            ?: ThemeSpec(name = "Ocean", seed = "#0B79C4", id = "ocean", level = 1)

        fun load(themeId: String = "ocean", glass: Boolean = true): Tokens {
            val spec: ThemeSpec = spec(themeId)
            val r = Tonal.roles(spec, dark = true)
            fun role(k: String) = r.getValue(k)
            val ac = role("primary")
            val bg = role("surfaceContainerLow")
            val s1 = role("surfaceContainerHigh")
            val s2 = role("surfaceContainerHighest")
            val s3 = mix(s2, role("onSurface"), 0.09)
            val acs = mix(role("secondaryContainer"), ac, 0.18)
            val onAcsHex = if (onColour(acs) == "#FFFFFF") mix(role("onSecondaryContainer"), "#FFFFFF", 0.1) else role("onSecondaryContainer")
            val onSurface = role("onSurface")
            return Tokens(
                bg = c(bg), s1 = c(s1), s2 = c(s2), s3 = c(s3),
                tx = c(onSurface), tx2 = c(role("onSurfaceVariant")),
                line = c(mix(s1, onSurface, 0.08)), line2 = c(mix(s1, onSurface, 0.14)), line3 = c(mix(s1, onSurface, 0.26)),
                track = c(mix(s1, onSurface, 0.28)), thumb = c(mix(s2, onSurface, 0.12)),
                ac = c(ac), onAc = c(onColour(ac)), acHover = c(mix(ac, "#FFFFFF", 0.12)),
                acs = c(acs), onAcs = c(onAcsHex), acText = c(ac), acGlow = withAlpha(c(ac), 0.35f),
                ok = c("#7DDB7F"), bad = c(role("error")), shadow = Color(0x73000000),
                washA = withAlpha(c(ac), if (glass) 0.42f else 0f),
                washB = withAlpha(c(role("tertiary")), if (glass) 0.38f else 0f),
                washC = withAlpha(c(role("secondary")), if (glass) 0.16f else 0f),
                panelAlpha = if (glass) 0.58f else 1f,
                roles = r,
            )
        }
    }
}
