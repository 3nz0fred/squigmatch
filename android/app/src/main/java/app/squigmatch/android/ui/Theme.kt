package app.squigmatch.android.ui

import app.squigmatch.shared.settings.AppSettings

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import app.squigmatch.android.ui.theme.isGlass
import app.squigmatch.shared.ui.theme.GlassValues
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.StyleState
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.blackened
import app.squigmatch.shared.ui.theme.glassLevel
import app.squigmatch.shared.ui.theme.schemeFor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTokens

/** The wallpaper (Material You) scheme; null before Android 12, which has none. */
@Composable
fun wallpaperScheme(dark: Boolean): ColorScheme? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
}

/**
 * Material 3 Expressive. [theme] is one of [AppSettings.theme]'s values. [spec] is the chosen colour theme (null or
 * the Default preset = the original blue scheme). [dynamicColour] takes the colours from the wallpaper instead
 * (Android 12+), which overrides [spec]. "black" keeps the dark scheme but makes the surfaces pure black for OLED.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SquigMatchTheme(
    theme: String = "system",
    dynamicColour: Boolean = true,
    spec: ThemeSpec? = null,
    style: String = StyleSpecs.CURRENT,
    glass: GlassValues? = null,
    content: @Composable () -> Unit,
) {
    val dark = ThemeSpecs.resolveDark(spec, theme, isSystemInDarkTheme())
    val black = ThemeSpecs.resolveBlack(spec, theme, dark)
    val wallpaper = if (dynamicColour) wallpaperScheme(dark) else null
    val base = when {
        wallpaper != null -> if (black) wallpaper.blackened() else wallpaper
        else -> schemeFor(spec, dark, black)
    }
    val styleState = StyleState(style, glass, dark, glassLevel(spec, wallpaper != null))
    val appearance = remember(spec, dark, black, styleState.isGlass, wallpaper?.primary) {
        smAppearance(spec, dark, black, styleState.isGlass, wallpaper?.primary?.toArgb())
    }
    // The seam with the Material screens: their colour roles take the design system's tokens (SmTokens.bridge), so
    // Compare, the Editor, Presets, Device and Settings share the Match tab's colours, in every mode and material.
    val scheme = remember(base, appearance) { bridgedScheme(base, appearance) }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        CompositionLocalProvider(LocalStyle provides styleState, LocalSmAppearance provides appearance, content = content)
    }
}

/** [base] with its colour roles replaced by the design system's tokens for [appearance] (see [SmTokens.bridge]). */
fun bridgedScheme(base: ColorScheme, appearance: SmAppearance): ColorScheme =
    SmTokens.of(appearance.spec, appearance.mode, appearance.material).bridge(base)

/** What the shared design system (SmTheme) is built from: the colour theme, the mode and the material. */
data class SmAppearance(val spec: ThemeSpec, val mode: SmMode, val material: SmMaterial)

/** The app's appearance as the design system sees it (null outside [SquigMatchTheme], e.g. a preview). */
val LocalSmAppearance = staticCompositionLocalOf<SmAppearance?> { null }

/** The Slate preset's seed: the app's default colour theme, used before the themes have loaded. */
private const val DEFAULT_SEED = "#415F91"

/**
 * The design-system appearance for the app's settings: [spec] (null = the default theme, or a seed taken from the
 * wallpaper colour [wallpaperPrimary] (ARGB) when Material You is on), [dark] and [black] as resolved, and Glass when the
 * Glass style is active. Flat otherwise.
 */
fun smAppearance(spec: ThemeSpec?, dark: Boolean, black: Boolean, glass: Boolean, wallpaperPrimary: Int? = null): SmAppearance {
    val chosen = when {
        wallpaperPrimary != null -> ThemeSpec(name = "Wallpaper", seed = "#%06X".format(wallpaperPrimary and 0xFFFFFF), id = "wallpaper", level = 2)
        spec != null -> spec
        else -> ThemeSpec(name = "Slate", seed = DEFAULT_SEED, id = "default", level = 1)
    }
    val mode = if (!dark) SmMode.Light else if (black) SmMode.Black else SmMode.Dark
    return SmAppearance(chosen, mode, if (glass) SmMaterial.Glass else SmMaterial.Flat)
}
