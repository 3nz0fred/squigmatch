package app.squigmatch.desktop

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmFonts

/** The desktop app's fonts (Segoe UI Variable, Cascadia Mono) for the design system. */
val DesktopFonts = SmFonts { mono, weight -> Fonts.of(mono, weight) }

/** The look of the window: a theme, a mode and a material. Until the settings screen exists it is the default (Ocean, dark, glass) unless a dev property says otherwise. */
data class Appearance(val spec: ThemeSpec, val mode: SmMode, val material: SmMaterial) {
    companion object {
        /** The theme of a preset id (Ocean when the id is unknown). */
        fun spec(themeId: String = "ocean"): ThemeSpec = ThemeSpecs.presets(readBundledText("themes.json")).firstOrNull { it.id == themeId }
            ?: ThemeSpec(name = "Ocean", seed = "#0B79C4", id = "ocean", level = 1)

        /** `-Dsquigmatch.theme=<id> -Dsquigmatch.mode=dark|black|light -Dsquigmatch.material=flat|glass` (dev only). */
        fun fromProperties(): Appearance = Appearance(
            spec(System.getProperty("squigmatch.theme") ?: "ocean"),
            when (System.getProperty("squigmatch.mode")?.lowercase()) { "black" -> SmMode.Black; "light" -> SmMode.Light; else -> SmMode.Dark },
            if (System.getProperty("squigmatch.material")?.lowercase() == "flat") SmMaterial.Flat else SmMaterial.Glass,
        )
    }
}
