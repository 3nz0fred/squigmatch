package app.squigmatch.shared.ui.tokens

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.theme.Tonal
import app.squigmatch.shared.ui.theme.ThemeSpec

private fun c(hex: String) = Color(0xFF000000.toInt() or hex.removePrefix("#").toInt(16))
private fun SmAlpha.colour() = c(hex).copy(alpha = alpha.toFloat())

/** The Reference design 2 tokens as Compose colours (see [SmPalette] for what each one means). */
@Immutable
class SmTokens(val palette: SmPalette) {
    val mode: SmMode get() = palette.mode
    val material: SmMaterial get() = palette.material
    val dark: Boolean get() = !palette.mode.isLight
    val glass: Boolean get() = palette.material == SmMaterial.Glass

    val bg = c(palette.bg)
    val s1 = c(palette.s1)
    val s2 = c(palette.s2)
    val s3 = c(palette.s3)
    /** A control held down: one step past hover. */
    val s4 = c(palette.pressed)
    val tx = c(palette.tx)
    val tx2 = c(palette.tx2)
    val line = c(palette.line)
    val line2 = c(palette.line2)
    val line3 = c(palette.line3)
    val track = c(palette.track)
    val thumb = c(palette.thumb)
    val ac = c(palette.ac)
    val onAc = c(palette.onAc)
    val acHover = c(palette.acHover)
    val acPressed = c(palette.acPressed)
    val acs = c(palette.acs)
    val onAcs = c(palette.onAcs)
    val acsHover = c(palette.acsHover)
    val acsPressed = c(palette.acsPressed)
    /** The signal as text, curves and the keyboard focus ring. */
    val acText = c(palette.acText)
    val acOutline = c(palette.acOutline)
    val acGlow = palette.acGlow.colour()
    val ok = c(palette.ok)
    val okGlow = palette.okGlow.colour()
    val warn = c(palette.warn)
    val bad = c(palette.bad)
    val badBg = bad.copy(alpha = 0.16f)
    val shadow = palette.shadow.colour()
    val washA = palette.washA.colour()
    val washB = palette.washB.colour()
    val washC = palette.washC.colour()
    val glassFill = palette.glassFill.colour()
    val glassLine = palette.glassLine.colour()
    val errorCurve = c(palette.errorCurve)
    val sourceCurve = c(palette.sourceCurve)
    val eqCurve = c(palette.eqCurve)

    /** Material 3 roles for the few Material pieces the design system leans on (text, icons, tooltips). */
    val scheme: ColorScheme by lazy {
        if (dark) darkColorScheme(
            primary = ac, onPrimary = onAc, secondaryContainer = acs, onSecondaryContainer = onAcs,
            background = bg, onBackground = tx, surface = s1, onSurface = tx, onSurfaceVariant = tx2,
            surfaceVariant = s2, surfaceContainer = s2, surfaceContainerHigh = s3, surfaceContainerHighest = s3,
            outline = line3, outlineVariant = line2, error = bad,
        ) else lightColorScheme(
            primary = ac, onPrimary = onAc, secondaryContainer = acs, onSecondaryContainer = onAcs,
            background = bg, onBackground = tx, surface = s1, onSurface = tx, onSurfaceVariant = tx2,
            surfaceVariant = s2, surfaceContainer = s2, surfaceContainerHigh = s3, surfaceContainerHighest = s3,
            outline = line3, outlineVariant = line2, error = bad,
        )
    }

    /**
     * The seam with the screens that are still Material: [base] (the Material scheme the app built) with the roles those
     * screens draw from replaced by these tokens, so a Material card, sheet, list or button takes the same colours as the
     * design system's. Every role the app reads is set (the scrim and outline-variant style leftovers keep [base]'s).
     * Surfaces follow how the design system layers them: a Material card (low and container) is a pane (s1), what sits on it
     * (high) is a control (s2), and highest is the hover fill (s3) in dark modes. In Light s3 is the window colour itself, so
     * highest stays s2 there: every container role stays visible on the window.
     * Text roles are kept legible (4.5:1) on every surface they can sit on: `primary`, `secondary`, `tertiary` and `error` are
     * used as text and as button fills, so each is the signal (or data, or error) tone pushed toward the ink until it reads on the
     * window, the panes, the controls and the container boxes below; each `on...` role is black or white, whichever reads better.
     * The snackbar uses a true inverse (the text colour as its fill, the window colour as its text).
     */
    fun bridge(base: ColorScheme): ColorScheme {
        val p = palette
        val light = !dark
        val ink = if (light) "#000000" else "#FFFFFF"
        val inverseInk = if (light) "#FFFFFF" else "#000000"
        fun on(bgHex: String) = if (ThemeRules.contrast(bgHex, "#000000") >= ThemeRules.contrast(bgHex, "#FFFFFF")) "#000000" else "#FFFFFF"
        val errorBox = Tonal.mix(p.s1, p.bad, 0.18)
        val tertiaryBox = p.s2
        // Glass: what a pane is really over: each backdrop (the window, each wash, all washes) under the pane's tint at the glass alpha
        val glassGrounds = if (!glass) emptyList() else SmPalette.glassBackdrops(p.bg, listOf(p.washA, p.washB, p.washC))
            .flatMap { back -> listOf(p.s1, p.s2, p.s3).map { Tonal.mix(back, it, p.glassFill.alpha) } }
        // Where the text-used roles sit. The tonal container (acs) is not one: nothing draws primary text on it (the filled buttons
        // and switches that use `primary` as a fill should keep the signal's own brightness).
        val grounds = listOf(p.bg, p.s1, p.s2, p.s3, errorBox, tertiaryBox) + glassGrounds
        fun text(tone: String) = ThemeRules.legible(tone, grounds, ThemeRules.MIN_TEXT_CONTRAST, ink)
        // body and muted text must also read on the lighter high and highest panes of Glass (the palette's glass alpha is tuned for the panel colour only)
        val onSurface = text(p.tx)
        val onSurfaceVariant = text(p.tx2)
        val primary = text(p.acText)
        val tertiary = text(p.sourceCurve)
        val error = text(p.bad)
        val errorOn = ThemeRules.legible(p.tx, listOf(errorBox), ThemeRules.MIN_TEXT_CONTRAST, ink)
        return base.copy(
            primary = c(primary), onPrimary = c(on(primary)),
            primaryContainer = acs, onPrimaryContainer = onAcs,
            secondary = c(primary), onSecondary = c(on(primary)),
            secondaryContainer = acs, onSecondaryContainer = onAcs,
            tertiary = c(tertiary), onTertiary = c(on(tertiary)),
            tertiaryContainer = c(tertiaryBox), onTertiaryContainer = tx,
            background = bg, onBackground = c(onSurface),
            surface = s1, onSurface = c(onSurface), onSurfaceVariant = c(onSurfaceVariant),
            surfaceDim = bg, surfaceBright = s3, surfaceTint = c(primary),
            surfaceContainerLowest = if (dark) bg else s1, surfaceContainerLow = s1, surfaceContainer = s1,
            surfaceContainerHigh = s2, surfaceContainerHighest = if (dark) s3 else s2, surfaceVariant = s2,
            outline = line3, outlineVariant = line2,
            error = c(error), onError = c(on(error)),
            errorContainer = c(errorBox), onErrorContainer = c(errorOn),
            // the snackbar: the text colour as its fill, the window colour as its text, the signal made legible on that fill
            inverseSurface = tx, inverseOnSurface = bg,
            inversePrimary = c(ThemeRules.legible(p.acText, listOf(p.tx), ThemeRules.MIN_TEXT_CONTRAST, inverseInk)),
        )
    }

    companion object {
        fun of(spec: ThemeSpec, mode: SmMode, material: SmMaterial) = SmTokens(SmPalette.build(spec, mode, material))
    }
}

/** Sizes by window-size class: desktop controls are 32 dp, phone hit targets 48 dp. */
@Immutable
class SmDensity(
    val name: String,
    /** The smallest pressable area (the hit target). */
    val target: Dp,
    /** The height of a button or a field. */
    val control: Dp,
    val radius: Dp,
    val body: TextUnit,
    val small: TextUnit,
    val icon: Dp,
    val switchWidth: Dp, val switchHeight: Dp,
    val sliderThumb: Dp,
    val knob: Dp,
) {
    companion object {
        val Desktop = SmDensity(
            "Desktop", target = 32.dp, control = 32.dp, radius = 7.dp, body = 12.5.sp, small = 11.5.sp, icon = 18.dp,
            switchWidth = 40.dp, switchHeight = 22.dp, sliderThumb = 20.dp, knob = 72.dp,
        )
        val Phone = SmDensity(
            "Phone", target = 48.dp, control = 48.dp, radius = 12.dp, body = 15.sp, small = 13.sp, icon = 22.dp,
            switchWidth = 52.dp, switchHeight = 32.dp, sliderThumb = 24.dp, knob = 96.dp,
        )

        /** Phone sizing below 600 dp wide (the Material compact class), desktop sizing otherwise. */
        fun forWidth(width: Dp): SmDensity = if (width < 600.dp) Phone else Desktop
    }
}

/** The fonts: text for words, mono for numbers only. The default is the platform's; the desktop app supplies Segoe UI and Cascadia. */
@Immutable
class SmFonts(val pick: (mono: Boolean, weight: FontWeight) -> FontFamily = { mono, _ -> if (mono) FontFamily.Monospace else FontFamily.Default })

val LocalSmTokens = staticCompositionLocalOf<SmTokens> { error("No SmTheme: wrap the content in SmTheme(spec, mode, material)") }
val LocalSmDensity = staticCompositionLocalOf { SmDensity.Desktop }
val LocalSmFonts = staticCompositionLocalOf { SmFonts() }

/**
 * Provides the design tokens, the sizing and the fonts to [content], and a Material colour scheme from the tokens (so
 * the Material pieces it uses, such as text and tooltips, match). [mode] is Dark, Black or Light; [material] is Flat or Glass.
 */
@Composable
fun SmTheme(
    spec: ThemeSpec,
    mode: SmMode = SmMode.Dark,
    material: SmMaterial = SmMaterial.Flat,
    density: SmDensity? = null,
    fonts: SmFonts = SmFonts(),
    /** The window width, when known: picks the sizing by window-size class (see [SmDensity.forWidth]) unless [density] is given. Desktop sizing when neither is known. */
    windowWidth: Dp? = null,
    content: @Composable () -> Unit,
) {
    val tokens = remember(spec, mode, material) { SmTokens.of(spec, mode, material) }
    SmTheme(tokens, density ?: windowWidth?.let { SmDensity.forWidth(it) } ?: SmDensity.Desktop, fonts, content)
}

/** [SmTheme] that measures its own width: phone sizing under 600 dp, desktop sizing above. */
@Composable
fun SmAdaptiveTheme(
    spec: ThemeSpec,
    mode: SmMode = SmMode.Dark,
    material: SmMaterial = SmMaterial.Flat,
    fonts: SmFonts = SmFonts(),
    content: @Composable () -> Unit,
) = androidx.compose.foundation.layout.BoxWithConstraints {
    SmTheme(spec, mode, material, windowWidth = maxWidth, fonts = fonts, content = content)
}

@Composable
fun SmTheme(tokens: SmTokens, density: SmDensity = SmDensity.Desktop, fonts: SmFonts = SmFonts(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = tokens.scheme) {
        CompositionLocalProvider(
            LocalSmTokens provides tokens, LocalSmDensity provides density, LocalSmFonts provides fonts,
            LocalContentColor provides tokens.tx,
            content = content,
        )
    }
}

/** A forced interaction state, for the design gallery and previews: the components draw hover, pressed or focus without a pointer. [only] limits it to one segment of a segmented control. */
@Immutable
data class SmForcedState(val hover: Boolean = false, val pressed: Boolean = false, val focused: Boolean = false, val only: Int? = null)

val LocalSmForcedState = compositionLocalOf<SmForcedState?> { null }
