package app.squigmatch.shared.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

// The pure parts of the Glass look (colour maths over a ColorScheme), shared by Android and the desktop app.

fun ColorScheme.roleColour(role: String): Color = when (role) {
    "secondary" -> secondary
    "tertiary" -> tertiary
    else -> primary
}

/**
 * The backdrop's peak blob alpha for [scheme]: the strongest at which the text stays readable over every blob, searched
 * down from the first stop capped by the wash cap of the theme's colourfulness [level].
 */
fun glassBackdropPeak(scheme: ColorScheme, v: GlassValues, level: Int = 1): Double = backdropPeakAlpha(
    listOf(scheme.onSurface.toArgb()), v.backdrop.blobs.map { scheme.roleColour(it.role).toArgb() },
    scheme.background.toArgb(), start = v.backdrop.peakStart(level), floor = 0.10,
)

/** What the window looks like behind a panel: every blob at [peak] over the window colour, and the bare window colour. */
fun glassBackdrops(scheme: ColorScheme, v: GlassValues, peak: Double): List<Int> {
    val bg = scheme.background.toArgb()
    return v.backdrop.blobs.map { composite(scheme.roleColour(it.role).toArgb(), peak, bg) } + bg
}

/**
 * Returns [color] adjusted for >= 4.5:1 readability on Glass panels when [isGlass] is true (matching [glassPanelTexts]);
 * returns [color] unchanged in Flat. For [ColorScheme.outline], checks the harder of `surfaceContainerHigh` and
 * `bandTop`; for all other roles (`primary`, `tertiary`, `error`), checks `surfaceContainerHigh`.
 */
fun glassSafeTextColor(
    color: Color,
    scheme: ColorScheme,
    dark: Boolean,
    isGlass: Boolean = true,
): Color {
    if (!isGlass) return color
    val text = scheme.onSurface.toArgb()
    val fill = scheme.surfaceContainerHigh.toArgb()
    val targetFill = if (color == scheme.outline) {
        val ink = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val bandTop = mixColours(scheme.surfaceContainerLow.toArgb(), ink, 0.10)
        listOf(fill, bandTop).minByOrNull { contrastRatio(color.toArgb(), it) }!!
    } else {
        fill
    }
    return Color(textSafe(color.toArgb(), text, targetFill))
}

/**
 * Every text colour drawn on a panel, a strip or the toolbar, as the PC app draws it (style.glass_panel_texts): body,
 * secondary, caption (outline made text-safe), link (primary), warning (tertiary) and error text, the last three made
 * text-safe on the input fill (surfaceContainerHigh) exactly like themes.roles_to_palette.
 */
fun glassPanelTexts(scheme: ColorScheme, dark: Boolean): List<Int> = listOf(
    scheme.onSurface.toArgb(),
    scheme.onSurfaceVariant.toArgb(),
    glassSafeTextColor(scheme.outline, scheme, dark, isGlass = true).toArgb(),
    glassSafeTextColor(scheme.primary, scheme, dark, isGlass = true).toArgb(),
    glassSafeTextColor(scheme.tertiary, scheme, dark, isGlass = true).toArgb(),
    glassSafeTextColor(scheme.error, scheme, dark, isGlass = true).toArgb(),
)

/**
 * The panel's fill alpha for [scheme], raised until every text colour of [glassPanelTexts] is readable over every
 * backdrop colour (cap 0.85); a colour that already fails on the plain window is skipped.
 */
fun glassPanelAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = stripAlpha(
    glassPanelTexts(scheme, dark), scheme.surfaceContainerLow.toArgb(),
    glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), scheme.background.toArgb(),
    if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/** The alpha of a frosted strip (a row of text on the window): every colour a strip carries must read over every blob. */
fun glassStripAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = stripAlpha(
    glassPanelTexts(scheme, dark) + scheme.primary.toArgb(),
    scheme.surfaceContainerLow.toArgb(), glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), scheme.background.toArgb(),
    if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/** The alpha of the window-coloured pill behind a status label: each colour reads at least min(4.5, its contrast on the plain window) over every blob. */
fun glassStatusPillAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = statusPillAlpha(
    listOf(scheme.error, scheme.tertiary).map { it.toArgb() }, scheme.background.toArgb(),
    glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/**
 * Contrast failures (>= 4.5:1) for [scheme] in Flat or Glass, matching squigmatch/ui/themes.py's unreadable() rules.
 * Empty means every checked text/surface pair reads cleanly.
 */
fun themeUnreadable(
    scheme: ColorScheme,
    isGlass: Boolean,
    dark: Boolean,
    glass: GlassValues?,
    level: Int = 1,
): List<String> {
    val bad = mutableListOf<String>()
    fun checkPair(label: String, fg: Color, bg: Color) {
        if (contrastRatio(fg.toArgb(), bg.toArgb()) < GLASS_MIN_CONTRAST - 1e-9) bad.add(label)
    }
    checkPair("onSurface on surface", scheme.onSurface, scheme.surface)
    checkPair("onSurface on surfaceContainerLow", scheme.onSurface, scheme.surfaceContainerLow)
    checkPair("onSurface on surfaceContainerHigh", scheme.onSurface, scheme.surfaceContainerHigh)
    checkPair("onSurface on surfaceContainerHighest", scheme.onSurface, scheme.surfaceContainerHighest)
    checkPair("onSurfaceVariant on surface", scheme.onSurfaceVariant, scheme.surface)
    checkPair("onSurfaceVariant on surfaceContainerLow", scheme.onSurfaceVariant, scheme.surfaceContainerLow)
    checkPair("onSurfaceVariant on surfaceContainerHighest", scheme.onSurfaceVariant, scheme.surfaceContainerHighest)
    checkPair("onPrimary on primary", scheme.onPrimary, scheme.primary)
    checkPair("onPrimaryContainer on primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer)
    checkPair("onSecondary on secondary", scheme.onSecondary, scheme.secondary)
    checkPair("onSecondaryContainer on secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer)
    checkPair("onTertiary on tertiary", scheme.onTertiary, scheme.tertiary)
    checkPair("onTertiaryContainer on tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer)
    checkPair("onError on error", scheme.onError, scheme.error)
    checkPair("onErrorContainer on errorContainer", scheme.onErrorContainer, scheme.errorContainer)
    checkPair("inverseOnSurface on inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface)
    checkPair("primary on surface", scheme.primary, scheme.surface)
    checkPair("primary on surfaceContainerLow", scheme.primary, scheme.surfaceContainerLow)
    checkPair("tertiary on surface", scheme.tertiary, scheme.surface)
    checkPair("tertiary on surfaceContainerLow", scheme.tertiary, scheme.surfaceContainerLow)
    checkPair("error on surface", scheme.error, scheme.surface)
    checkPair("error on surfaceContainerLow", scheme.error, scheme.surfaceContainerLow)

    if (!isGlass || glass == null) return bad

    val bg = scheme.background.toArgb()
    val panel = scheme.surfaceContainerLow.toArgb()
    val fill = scheme.surfaceContainerHigh.toArgb()
    val peak = glassBackdropPeak(scheme, glass, level)
    val backs = glassBackdrops(scheme, glass, peak)
    val panelAlpha = glassPanelAlpha(scheme, dark, glass, level)
    val stripAlpha = glassStripAlpha(scheme, dark, glass, level)
    val pillAlpha = glassStatusPillAlpha(scheme, dark, glass, level)
    val panelTexts = glassPanelTexts(scheme, dark)
    val panelSurfaces = backs.map { composite(panel, panelAlpha, it) }
    val stripSurfaces = backs.map { composite(panel, stripAlpha, it) }
    val pillSurfaces = backs.map { composite(bg, pillAlpha, it) }
    val fillSurfaces = panelSurfaces.map { composite(fill, panelAlpha, it) }

    val onSurface = scheme.onSurface.toArgb()
    if (backs.any { contrastRatio(onSurface, it) < GLASS_MIN_CONTRAST - 1e-9 }) {
        bad.add("onSurface over Glass wash")
    }
    for (t in panelTexts) {
        if (panelSurfaces.any { contrastRatio(t, it) < GLASS_MIN_CONTRAST - 1e-9 }) {
            bad.add("panel text over Glass panel")
            break
        }
    }
    for (t in panelTexts + scheme.primary.toArgb()) {
        if (stripSurfaces.any { contrastRatio(t, it) < GLASS_MIN_CONTRAST - 1e-9 }) {
            bad.add("strip text over Glass strip")
            break
        }
    }
    for (t in listOf(scheme.tertiary.toArgb(), scheme.error.toArgb())) {
        val want = minOf(GLASS_MIN_CONTRAST, contrastRatio(t, bg))
        if (pillSurfaces.any { contrastRatio(t, it) < want - 1e-9 }) {
            bad.add("status text on Glass status pill")
            break
        }
    }
    for (t in panelTexts) {
        if (fillSurfaces.any { contrastRatio(t, it) < GLASS_MIN_CONTRAST - 1e-9 }) {
            bad.add("fill text on Glass fill")
            break
        }
    }
    return bad
}

/** True when [spec] passes all text readability rules in Flat or Glass for [dark]/[trueBlack]. */
fun isThemeReadable(
    spec: ThemeSpec?,
    isGlass: Boolean,
    dark: Boolean,
    trueBlack: Boolean,
    glass: GlassValues?,
): Boolean = themeUnreadable(
    scheme = schemeFor(spec, dark, trueBlack),
    isGlass = isGlass,
    dark = dark,
    glass = glass,
    level = spec?.colourfulness ?: 1,
).isEmpty()

/** Filters [gallery] to themes whose text/surface pairs pass readability in the active look. */
fun visibleGallery(
    gallery: List<ThemeSpec>,
    isGlass: Boolean,
    appTheme: String,
    systemDark: Boolean,
    glass: GlassValues?,
    readable: (ThemeSpec, Boolean, Boolean, Boolean, GlassValues?) -> Boolean = ::isThemeReadable,
): List<ThemeSpec> = gallery.filter { spec ->
    val dark = ThemeSpecs.resolveDark(spec, appTheme, systemDark)
    val trueBlack = ThemeSpecs.resolveBlack(spec, appTheme, dark)
    readable(spec, isGlass && glass != null, dark, trueBlack, glass)
}

/**
 * If [themeId] names a custom theme that fails readability in [appTheme] / [isGlass], falls back to `"default"`
 * (Slate), matching squigmatch/ui/appearance.py.
 */
fun fallbackThemeIdIfUnreadable(
    themeId: String,
    themes: ThemeState,
    isGlass: Boolean,
    appTheme: String,
    systemDark: Boolean,
    glass: GlassValues?,
    readable: (ThemeSpec, Boolean, Boolean, Boolean, GlassValues?) -> Boolean = ::isThemeReadable,
): String {
    if (!themeId.startsWith(CUSTOM_PREFIX)) return themeId
    val spec = themes.find(themeId) ?: return themeId
    val dark = ThemeSpecs.resolveDark(spec, appTheme, systemDark)
    val trueBlack = ThemeSpecs.resolveBlack(spec, appTheme, dark)
    return if (readable(spec, isGlass && glass != null, dark, trueBlack, glass)) themeId else "default"
}
