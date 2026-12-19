package app.squigmatch.android.ui


import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme

/**
 * The shared design system for a screen: tokens, sizing (phone targets under 600 dp wide) and the Material colours the
 * few Material pieces use, all from the app's theme setting ([SquigMatchTheme] provides it, so changing the theme in
 * Settings restyles live). Without that (a preview) it falls back to the default theme.
 */
@Composable
fun SmAppTheme(content: @Composable () -> Unit) {
    val appearance = LocalSmAppearance.current
        ?: SmAppearance(ThemeSpec(name = "Slate", seed = "#415F91", id = "default", level = 1), SmMode.Dark, SmMaterial.Flat)
    SmTheme(appearance.spec, appearance.mode, appearance.material, windowWidth = LocalConfiguration.current.screenWidthDp.dp, content = content)
}
