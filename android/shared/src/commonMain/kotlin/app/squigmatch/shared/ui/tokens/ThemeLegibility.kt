package app.squigmatch.shared.ui.tokens

import app.squigmatch.shared.ui.theme.ThemeSpec

/**
 * Whether a theme can be read as the design system draws it ([SmPalette]): text at 4.5:1 and signals at 3:1, in Flat
 * and Glass, each Dark, Black and Light. Text and the accent are held to it on the solid surfaces and on the glass
 * panels; the status colours and curves on the solid panel only (over the strongest glass wash the fixed warning
 * colour of the built-in presets themselves is a little under 3:1, so a theme can't be refused for that).
 */
object ThemeLegibility {
    val LOOKS: List<Pair<SmMaterial, SmMode>> = SmMaterial.entries.flatMap { material -> SmMode.entries.map { material to it } }

    fun lookName(material: SmMaterial, mode: SmMode) = "${material.name} ${mode.name}"

    /** The colour pairs of [p] that are too weak, in plain words. Empty when everything reads. */
    fun failingPairs(p: SmPalette): List<String> {
        val bad = mutableListOf<String>()
        fun need(name: String, fg: String, bgs: List<String>, min: Double) {
            if (bgs.any { ThemeRules.contrast(fg, it) < min }) bad += name
        }
        val text = ThemeRules.MIN_TEXT_CONTRAST
        val signal = ThemeRules.MIN_SIGNAL_CONTRAST
        val glass = if (p.material == SmMaterial.Glass) p.glassPanels() else emptyList()
        for ((where, bg) in listOf("the window" to p.bg, "a panel" to p.s1, "a control" to p.s2, "a hovered control" to p.s3, "a pressed control" to p.pressed)) {
            need("text on $where", p.tx, listOf(bg), text)
            need("muted text on $where", p.tx2, listOf(bg), text)
        }
        need("text on a glass panel", p.tx, glass, text)
        need("muted text on a glass panel", p.tx2, glass, text)
        need("button text", p.onAc, listOf(p.ac, p.acHover, p.acPressed), text)
        need("selected text", p.onAcs, listOf(p.acs, p.acsHover, p.acsPressed), text)
        need("accent on the window", p.acText, listOf(p.bg), signal)
        need("accent on a panel", p.acText, listOf(p.s1), signal)
        need("accent on a glass panel", p.acText, glass, signal)
        val panels = listOf(p.s1)
        need("error", p.bad, panels, signal)
        need("success", p.ok, panels, signal)
        need("warning", p.warn, panels, signal)
        need("source curve", p.sourceCurve, panels, signal)
        need("error curve", p.errorCurve, panels, signal)
        need("EQ curve", p.eqCurve, listOf(p.s1), signal)
        return bad
    }

    /** The names of the looks in which [spec] does not read. */
    fun failingLooks(spec: ThemeSpec): List<String> =
        LOOKS.filter { failingPairs(SmPalette.build(spec, it.second, it.first)).isNotEmpty() }.map { lookName(it.first, it.second) }

    /** What the editor says when [looks] is not empty (the PC app's words). */
    fun warning(looks: List<String>): String? =
        looks.takeIf { it.isNotEmpty() }?.let { "This can't be saved: its text would be hard to read in ${it.joinToString(", ")}." }
}
