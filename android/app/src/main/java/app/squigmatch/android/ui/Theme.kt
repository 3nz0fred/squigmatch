package app.squigmatch.android.ui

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
    val scheme = when {
        wallpaper != null -> if (black) wallpaper.blackened() else wallpaper
        else -> schemeFor(spec, dark, black)
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        CompositionLocalProvider(LocalStyle provides StyleState(style, glass, dark, glassLevel(spec, wallpaper != null)), content = content)
    }
}
