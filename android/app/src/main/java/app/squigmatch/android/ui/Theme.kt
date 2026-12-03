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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Fallback scheme (Android 11 and older, no wallpaper colours): the blue-seeded M3 roles 7.4.0 used.
private val Dark = darkColorScheme(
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

private val Light = lightColorScheme(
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

/**
 * Material 3 Expressive. [theme] is one of [AppSettings.theme]'s values. [dynamicColour] uses the wallpaper
 * colours where the device has them (Android 12+). "black" keeps the dark scheme but makes the surfaces
 * pure black for OLED screens.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SquigMatchTheme(theme: String = "system", dynamicColour: Boolean = true, content: @Composable () -> Unit) {
    val dark = resolveDark(theme, isSystemInDarkTheme())
    val context = LocalContext.current
    val useWallpaper = dynamicColour && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val base = when {
        useWallpaper -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    val scheme = if (theme == "black" && dark) base.blackened() else base
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}

/** Near-black surfaces for OLED screens. The accent colours are unchanged. */
private fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF1C1C1C),
)
