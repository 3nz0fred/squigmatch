package app.squigmatch.android.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import app.squigmatch.android.ui.theme.GlassValues
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.StyleState
import app.squigmatch.android.ui.theme.ThemeSpec
import app.squigmatch.android.ui.theme.ThemeSpecs
import app.squigmatch.android.ui.theme.Tonal
import app.squigmatch.android.ui.theme.argb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Fallback scheme (Android 11 and older, no wallpaper colours): the blue-seeded M3 roles 7.4.0 used.
internal val Dark = darkColorScheme(
    primary = Color(0xFFA8C7FF), onPrimary = Color(0xFF0A305F),
    primaryContainer = Color(0xFF284777), onPrimaryContainer = Color(0xFFD6E3FF),
    secondaryContainer = Color(0xFF3E4759), onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFFE3BADA), tertiaryContainer = Color(0xFF5B3D57), onTertiaryContainer = Color(0xFFFFD7F5),
    background = Color(0xFF111318), surface = Color(0xFF111318),
    surfaceContainerLowest = Color(0xFF0C0E13), surfaceContainerLow = Color(0xFF191C20),
    surfaceContainer = Color(0xFF1D2024), surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
    onSurface = Color(0xFFE2E2E9), onSurfaceVariant = Color(0xFFC4C6D0),
    outline = Color(0xFF8E9099), outlineVariant = Color(0xFF44474F),
)

internal val Light = lightColorScheme(
    primary = Color(0xFF415F91), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E3FF), onPrimaryContainer = Color(0xFF001B3E),
    secondaryContainer = Color(0xFFDAE2F9), onSecondaryContainer = Color(0xFF131C2B),
    tertiary = Color(0xFF715573), tertiaryContainer = Color(0xFFFCD7FB), onTertiaryContainer = Color(0xFF29132D),
)

/** Whether the app is drawn dark. "system" follows the device; the other three are fixed. */
fun resolveDark(theme: String, systemDark: Boolean): Boolean = when (theme) {
    "light" -> false
    "dark", "black" -> true
    else -> systemDark
}

/** The scheme for a generated theme (the roles of [Tonal.roles] as Material 3 colours). */
fun schemeFromRoles(r: Map<String, String>, dark: Boolean): ColorScheme {
    fun c(role: String) = Color(argb(r.getValue(role)))
    // every role is given, so the light and dark builders would produce the same thing
    return lightColorScheme(
        primary = c("primary"), onPrimary = c("onPrimary"), primaryContainer = c("primaryContainer"),
        onPrimaryContainer = c("onPrimaryContainer"), inversePrimary = c("inversePrimary"),
        secondary = c("secondary"), onSecondary = c("onSecondary"), secondaryContainer = c("secondaryContainer"),
        onSecondaryContainer = c("onSecondaryContainer"),
        tertiary = c("tertiary"), onTertiary = c("onTertiary"), tertiaryContainer = c("tertiaryContainer"),
        onTertiaryContainer = c("onTertiaryContainer"),
        background = c("background"), onBackground = c("onBackground"), surface = c("surface"),
        onSurface = c("onSurface"), surfaceVariant = c("surfaceVariant"), onSurfaceVariant = c("onSurfaceVariant"),
        surfaceTint = c("surfaceTint"), inverseSurface = c("inverseSurface"), inverseOnSurface = c("inverseOnSurface"),
        error = c("error"), onError = c("onError"), errorContainer = c("errorContainer"),
        onErrorContainer = c("onErrorContainer"), outline = c("outline"), outlineVariant = c("outlineVariant"),
        scrim = c("scrim"), surfaceBright = c("surfaceBright"), surfaceDim = c("surfaceDim"),
        surfaceContainer = c("surfaceContainer"), surfaceContainerHigh = c("surfaceContainerHigh"),
        surfaceContainerHighest = c("surfaceContainerHighest"), surfaceContainerLow = c("surfaceContainerLow"),
        surfaceContainerLowest = c("surfaceContainerLowest"),
    )
}

/** The scheme [spec] gives in light or dark (and true black), as the app draws it. A null or legacy spec is the app's original scheme. */
fun schemeFor(spec: ThemeSpec?, dark: Boolean, trueBlack: Boolean): ColorScheme {
    val base = if (spec == null || spec.legacy) { if (dark) Dark else Light } else schemeFromRoles(Tonal.roles(spec, dark, trueBlack), dark)
    return if (trueBlack && dark && (spec == null || spec.legacy)) base.blackened() else base
}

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

/** The colourfulness that caps the Glass wash: 1 for the wallpaper (dynamic) colours, else the theme's own (1 without one). */
fun glassLevel(spec: ThemeSpec?, dynamicInUse: Boolean): Int = if (dynamicInUse) 1 else spec?.colourfulness ?: 1

/** Near-black surfaces for OLED screens. The accent colours are unchanged. */
internal fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF1C1C1C),
)
