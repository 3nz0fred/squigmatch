package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.Tonal

/** A colour that is not opaque: "#RRGGBB" and an alpha. */
data class SmAlpha(val hex: String, val alpha: Double)

/**
 * The Reference design 2 tokens of one theme in one mode, as "#RRGGBB" strings (SmTokens turns them into Compose
 * colours). Derived from the generated roles the way reference-2/match.html's tokens() does it (the hybrid mapping),
 * with ThemeRules' legibility floors applied on top. The names follow the prototype: bg, s1, s2, s3 (window, panel,
 * control, hover), line, line2, line3, track, thumb, ac (the signal fill), actx (the signal as text and curves).
 */
data class SmPalette(
    val mode: SmMode,
    val material: SmMaterial,
    val bg: String, val s1: String, val s2: String, val s3: String,
    val pressed: String,
    val tx: String, val tx2: String,
    val line: String, val line2: String, val line3: String,
    val track: String, val thumb: String,
    val ac: String, val onAc: String, val acHover: String, val acPressed: String,
    val acs: String, val onAcs: String, val acsHover: String, val acsPressed: String,
    /** The signal as text, curves and the focus ring (darker than [ac] in light mode). */
    val acText: String,
    /** What outlines a fill that carries on/value state (a switch track, a slider fill): the fill itself where it reaches 3:1 on the panel, else the darker signal text tone. */
    val acOutline: String,
    val ok: String, val okGlow: SmAlpha, val warn: String, val bad: String,
    val shadow: SmAlpha, val acGlow: SmAlpha,
    val washA: SmAlpha, val washB: SmAlpha, val washC: SmAlpha,
    val glassFill: SmAlpha, val glassLine: SmAlpha,
    val errorCurve: String, val sourceCurve: String,
    /** The EQ curve where it is drawn beside Source + EQ (which is [acText]): a duller tone of the signal. */
    val eqCurve: String,
) {
    /** The panel colours glass can show: the glass fill over the plain window, each wash at its peak, and the washes stacked. */
    fun glassPanels(): List<String> = glassBackdrops(bg, washes()).map { Tonal.mix(it, s1, glassFill.alpha) }

    private fun washes() = listOf(washA, washB, washC)

    companion object {
        private fun mix(a: String, b: String, t: Double) = Tonal.mix(a, b, t)

        /** The window colour, then each wash at its peak over it, then all of them stacked: the worst backdrops a glass pane can sit on. */
        fun glassBackdrops(bg: String, washes: List<SmAlpha>): List<String> {
            fun over(under: String, w: SmAlpha) = Tonal.mix(under, w.hex, w.alpha)
            return listOf(bg) + washes.map { over(bg, it) } + washes.fold(bg) { acc, w -> over(acc, w) }
        }

        private fun glassLegible(bg: String, s1: String, alpha: Double, washes: List<SmAlpha>, tx: String, tx2: String, sig: String): Boolean =
            glassBackdrops(bg, washes).all { back ->
                val panel = Tonal.mix(back, s1, alpha)
                ThemeRules.contrast(tx, panel) >= ThemeRules.MIN_TEXT_CONTRAST && ThemeRules.contrast(tx2, panel) >= ThemeRules.MIN_TEXT_CONTRAST &&
                    ThemeRules.contrast(sig, panel) >= ThemeRules.MIN_SIGNAL_CONTRAST
            }

        fun build(spec: ThemeSpec, mode: SmMode, material: SmMaterial = SmMaterial.Flat): SmPalette {
            val r = ThemeRules.roles(spec, mode)
            val light = mode.isLight
            val black = mode == SmMode.Black
            fun role(k: String) = r.getValue(k)
            val ink = if (light) "#000000" else "#FFFFFF"

            // lifted surfaces: clear steps between window, panel, control and hover
            val bg = if (light) role("surfaceContainerHigh") else if (black) "#000000" else role("surfaceContainerLow")
            val s1 = if (light) role("surfaceContainerLowest") else if (black) role("surfaceContainer") else role("surfaceContainerHigh")
            val s2 = if (light) role("surfaceContainerLow") else role("surfaceContainerHighest")
            val s3 = if (light) role("surfaceContainerHigh") else mix(s2, role("onSurface"), 0.09)
            val pressed = mix(s3, role("onSurface"), 0.07)
            val surfaces = listOf(bg, s1, s2, s3, pressed)

            val tx = ThemeRules.legible(role("onSurface"), surfaces, ThemeRules.MIN_TEXT_CONTRAST, ink)
            val tx2 = ThemeRules.legible(role("onSurfaceVariant"), surfaces, ThemeRules.MIN_TEXT_CONTRAST, ink)

            // the signal: one tone for text, curves, fills and LEDs (light mode: deep, with white on it, as the user chose)
            val panels = listOf(bg, s1)
            val acText = ThemeRules.legible(ThemeRules.signal(spec, mode, r), panels, ThemeRules.MIN_SIGNAL_CONTRAST, ink)
            val ac = acText
            val onAc = ThemeRules.onColour(ac)
            // hover and pressed move the fill by a fixed amount, less where that would cost the text on it its legibility
            fun state(base: String, towards: String, amount: Double, fg: String): String {
                var a = amount
                while (a > 0.0 && ThemeRules.contrast(fg, mix(base, towards, a)) < ThemeRules.MIN_TEXT_CONTRAST) a -= 0.01
                return mix(base, towards, a.coerceAtLeast(0.0))
            }
            val acHover = state(ac, if (light) "#000000" else "#FFFFFF", 0.12, onAc)
            val acPressed = state(ac, "#000000", if (light) 0.22 else 0.12, onAc)

            val acs = if (light) role("secondaryContainer") else mix(role("secondaryContainer"), ac, 0.18)
            val onAcsBase = if (ThemeRules.onColour(acs) == "#FFFFFF") mix(role("onSecondaryContainer"), "#FFFFFF", 0.1) else role("onSecondaryContainer")
            val onAcs = ThemeRules.legible(onAcsBase, listOf(acs), ThemeRules.MIN_TEXT_CONTRAST, if (ThemeRules.onColour(acs) == "#FFFFFF") "#FFFFFF" else "#000000")
            // hover and pressed move the selected fill towards its text; less far where that would cost legibility
            val acsHover = state(acs, onAcs, 0.10, onAcs)
            // pressed is always darker than resting (limited only where the text on it would lose legibility)
            val acsPressed = state(acs, "#000000", if (light) 0.16 else 0.14, onAcs)

            val ok = if (light) "#2E7D32" else "#7DDB7F"
            val warn = if (light) "#9A6700" else "#F2C14E"
            val bad = ThemeRules.legible(role("error"), panels, ThemeRules.MIN_SIGNAL_CONTRAST, ink)
            val data = ThemeRules.dataColours(spec, mode, r, acText)

            // glass panes are translucent: raise the fill until text stays legible over the strongest wash behind it
            val washes = listOf(
                SmAlpha(ac, if (light) 0.40 else 0.42), SmAlpha(role("tertiary"), if (light) 0.34 else 0.38), SmAlpha(role("secondary"), if (light) 0.18 else 0.16),
            )
            var glassAlpha = if (light) 0.62 else 0.58
            while (glassAlpha < 1.0 && !glassLegible(bg, s1, glassAlpha, washes, tx, tx2, acText)) glassAlpha = Math.round((glassAlpha + 0.02) * 100) / 100.0

            return SmPalette(
                mode = mode, material = material,
                bg = bg, s1 = s1, s2 = s2, s3 = s3, pressed = pressed,
                tx = tx, tx2 = tx2,
                line = mix(s1, role("onSurface"), if (light) 0.10 else 0.08),
                line2 = mix(s1, role("onSurface"), if (light) 0.16 else 0.14),
                line3 = mix(s1, role("onSurface"), if (light) 0.30 else 0.26),
                track = mix(s1, role("onSurface"), if (light) 0.22 else 0.28),
                thumb = if (light) "#FFFFFF" else mix(s2, role("onSurface"), 0.12),
                ac = ac, onAc = onAc, acHover = acHover, acPressed = acPressed,
                acs = acs, onAcs = onAcs, acsHover = acsHover, acsPressed = acsPressed,
                acText = acText, acOutline = if (ThemeRules.contrast(ac, s1) >= ThemeRules.MIN_SIGNAL_CONTRAST) ac else acText,
                ok = ok, okGlow = if (light) SmAlpha("#2E7D32", 0.18) else SmAlpha("#7DDB7F", 0.20), warn = warn, bad = bad,
                shadow = SmAlpha("#000000", if (light) 0.12 else 0.45),
                acGlow = SmAlpha(ac, if (light) 0.25 else 0.35),
                // richer glass: two coloured fields behind translucent panels
                washA = SmAlpha(ac, if (light) 0.40 else 0.42),
                washB = SmAlpha(role("tertiary"), if (light) 0.34 else 0.38),
                washC = SmAlpha(role("secondary"), if (light) 0.18 else 0.16),
                glassFill = SmAlpha(s1, glassAlpha),
                glassLine = SmAlpha(if (light) "#FFFFFF" else role("onSurface"), if (light) 0.70 else 0.10),
                errorCurve = data.error, sourceCurve = data.source,
                eqCurve = ThemeRules.eqCurve(acText, listOf(s1, s2), ink),
            )
        }
    }
}
