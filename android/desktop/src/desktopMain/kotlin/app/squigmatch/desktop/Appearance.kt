package app.squigmatch.desktop

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.ThemeState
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

/** The theme the window opens with: the saved one, or Ocean when none was ever chosen. */
internal fun startThemeId(saved: AppSettings): String = if (saved.themeChosen) saved.themeId else "ocean"

/** The id the settings store for this theme: a preset's own, or "custom:<name>" for one of the user's. */
internal val ThemeSpec.storedId: String get() = id ?: (CUSTOM_PREFIX + name)

/** The theme to draw for a saved id, and what to tell the user when it is not there (Ocean is drawn instead). */
internal data class ChosenTheme(val spec: ThemeSpec, val missing: String?)

internal fun themeFor(themeId: String, themes: ThemeState): ChosenTheme {
    themes.find(themeId)?.let { return ChosenTheme(it, null) }
    val what = if (themeId.startsWith(CUSTOM_PREFIX)) "Your theme \"${themeId.removePrefix(CUSTOM_PREFIX)}\"" else "The chosen colour theme"
    return ChosenTheme(Appearance.spec("ocean"), "$what couldn't be found, so Ocean is shown.")
}

/** These settings with the theme picked in the settings window. */
internal fun AppSettings.withTheme(spec: ThemeSpec): AppSettings = copy(themeId = spec.storedId, themeChosen = true)

/** These settings with the mode and material picked; the saved theme stays, even one that can't be found just now. */
internal fun AppSettings.withLook(mode: SmMode, material: SmMaterial): AppSettings = copy(
    theme = when (mode) { SmMode.Black -> "black"; SmMode.Light -> "light"; SmMode.Dark -> "dark" },
    style = if (material == SmMaterial.Glass) "glass" else "current",
)

/** These settings with a whole look. */
internal fun AppSettings.withAppearance(next: Appearance): AppSettings = withTheme(next.spec).withLook(next.mode, next.material)
