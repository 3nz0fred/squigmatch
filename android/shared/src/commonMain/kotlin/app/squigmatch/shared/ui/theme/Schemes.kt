package app.squigmatch.shared.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Fallback scheme (Android 11 and older, no wallpaper colours): the blue-seeded M3 roles 7.4.0 used.
val LegacyDarkScheme = darkColorScheme(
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

val LegacyLightScheme = lightColorScheme(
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
    val base = if (spec == null || spec.legacy) { if (dark) LegacyDarkScheme else LegacyLightScheme } else schemeFromRoles(Tonal.roles(spec, dark, trueBlack), dark)
    return if (trueBlack && dark && (spec == null || spec.legacy)) base.blackened() else base
}

/** The colourfulness that caps the Glass wash: 1 for the wallpaper (dynamic) colours, else the theme's own (1 without one). */
fun glassLevel(spec: ThemeSpec?, dynamicInUse: Boolean): Int = if (dynamicInUse) 1 else spec?.colourfulness ?: 1

/** Near-black surfaces for OLED screens. The accent colours are unchanged. */
fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF1C1C1C),
)
