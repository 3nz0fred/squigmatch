package app.squigmatch.android.ui.theme

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import kotlin.math.max

/** The chosen style and, for Glass, the shared values. [dark] is the resolved theme family (never computed from colours). */
data class StyleState(val name: String, val glass: GlassValues?, val dark: Boolean = false)

val StyleState.isGlass: Boolean get() = name == StyleSpecs.GLASS && glass != null

val LocalStyle = staticCompositionLocalOf { StyleState(StyleSpecs.CURRENT, null) }

/** Haze blurs live from Android 12 (API 31); older phones get Haze's tint fallback. */
fun useLiveBlur(sdkInt: Int): Boolean = sdkInt >= 31

/** Reads styles.json from the app's assets once. Missing or broken: a warning in the log, and null (Glass unavailable). */
object StyleAssets {
    private const val TAG = "SquigMatch"

    fun load(app: Application): GlassValues? = try {
        val values = StyleSpecs.parse(app.assets.open(StyleSpecs.FILE).bufferedReader().use { it.readText() })
        if (values == null) Log.w(TAG, "${StyleSpecs.FILE} is not valid; the Glass style is unavailable")
        values
    } catch (e: Exception) {
        Log.w(TAG, "${StyleSpecs.FILE} could not be read; the Glass style is unavailable", e)
        null
    }
}

private fun ColorScheme.roleColour(role: String): Color = when (role) {
    "secondary" -> secondary
    "tertiary" -> tertiary
    else -> primary
}

/** The backdrop's peak blob alpha for [scheme]: the strongest at which the text stays readable over every blob. */
fun glassBackdropPeak(scheme: ColorScheme, v: GlassValues): Double = backdropPeakAlpha(
    listOf(scheme.onSurface.toArgb()), v.backdrop.blobs.map { scheme.roleColour(it.role).toArgb() },
    scheme.background.toArgb(), start = v.backdrop.stops[0], floor = 0.10,
)

/** What the window looks like behind a panel: every blob at [peak] over the window colour, and the bare window colour. */
fun glassBackdrops(scheme: ColorScheme, v: GlassValues, peak: Double): List<Int> {
    val bg = scheme.background.toArgb()
    return v.backdrop.blobs.map { composite(scheme.roleColour(it.role).toArgb(), peak, bg) } + bg
}

/** The panel's fill alpha for [scheme], raised until the text is readable over every backdrop colour (cap 0.85). */
fun glassPanelAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues): Double = safePanelAlpha(
    scheme.onSurface.toArgb(), scheme.surfaceContainerLow.toArgb(),
    glassBackdrops(scheme, v, glassBackdropPeak(scheme, v)), if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

private val LocalHaze = compositionLocalOf<HazeState?> { null }

/**
 * The window background. Current: just [content]. Glass: the window colour with the soft colour blobs (as the PC
 * app's backdrop), which Haze blurs behind every [GlassSurface].
 */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val style = LocalStyle.current
    val v = style.glass
    if (!style.isGlass || v == null) { content(); return }
    val scheme = MaterialTheme.colorScheme
    val hazeState = remember { HazeState() }
    val peak = remember(scheme) { glassBackdropPeak(scheme, v).toFloat() }
    Box(modifier) {
        Box(
            Modifier.matchParentSize().hazeSource(hazeState).background(scheme.background).drawBehind {
                val reach = max(size.width, size.height)            // radius_basis "max_side"
                val stops = v.backdrop.stops
                for (b in v.backdrop.blobs) {
                    val c = scheme.roleColour(b.role)
                    val centre = Offset((b.x * size.width).toFloat(), (b.y * size.height).toFloat())
                    val radius = (b.r * reach).toFloat()
                    val brush = Brush.radialGradient(
                        colorStops = Array(stops.size) { i ->
                            (i.toFloat() / (stops.size - 1)) to c.copy(alpha = (peak * stops[i] / stops[0]).toFloat())
                        },
                        center = centre, radius = radius,
                    )
                    drawCircle(brush, radius, centre)
                }
            },
        )
        CompositionLocalProvider(LocalHaze provides hazeState) { content() }
    }
}

/** The elevation shadow Glass draws: none without live blur (a translucent panel would show it through and darken). */
fun shadowFor(liveBlur: Boolean, v: GlassValues): Dp = if (liveBlur) (v.shadowBlurPx / 3).dp else 0.dp

/**
 * A panel. Current: exactly the Surface the app used before ([color], [border] and [contentColor] go straight to it).
 * Glass: the backdrop blurred by blur_px, tinted with the panel colour (always surfaceContainerLow at the safe alpha, so
 * [color] is ignored), with a 1 dp edge that is brighter along the top (so [border] is ignored), and a soft shadow
 * (only where the blur is live). Both styles provide [contentColor] to the content, as Surface does.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    color: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    val style = LocalStyle.current
    val v = style.glass
    if (!style.isGlass || v == null) {
        if (shape == null) Surface(modifier, color = color, contentColor = contentColor, border = border, content = content)
        else Surface(modifier, shape = shape, color = color, contentColor = contentColor, border = border, content = content)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val dark = style.dark
    val alpha = remember(scheme, dark) { glassPanelAlpha(scheme, dark, v).toFloat() }
    val tint = scheme.surfaceContainerLow.copy(alpha = alpha)
    val hazeState = LocalHaze.current
    val panelShape = shape ?: RoundedCornerShape(v.radiusPx.dp)
    val liveBlur = useLiveBlur(Build.VERSION.SDK_INT)
    val blurStyle = remember(tint, v.blurPx, liveBlur) {
        HazeBlurStyle {
            blurEnabled(liveBlur)
            blurRadius(v.blurPx.dp)
            backgroundColor(Color.Transparent)
            colorEffects(listOf(HazeColorEffect.tint(tint)))
            fallbackColorEffect(HazeColorEffect.tint(tint))
        }
    }
    val edge = (if (dark) Color.White else scheme.onSurface).copy(alpha = v.edgeAlpha.toFloat())
    val top = Color.White.copy(alpha = v.topHighlightAlpha.toFloat())
    val shadowColour = Color.Black.copy(alpha = v.shadowAlpha.toFloat())
    // the blur radius of the Windows shadow is about three times the elevation Compose draws
    var m = modifier.shadow(shadowFor(liveBlur, v), panelShape, ambientColor = shadowColour, spotColor = shadowColour)
        .clip(panelShape)
    m = if (hazeState != null) m.hazeBlur(HazeInput.Sources(hazeState), blurStyle) else m.background(tint)
    Box(
        m.border(1.dp, Brush.verticalGradient(listOf(top, edge)), panelShape)
            // what Material3 Surface does: one traversal group, and touches stop here
            .semantics(mergeDescendants = false) { isTraversalGroup = true }
            .pointerInput(Unit) {},
        propagateMinConstraints = true,
    ) { CompositionLocalProvider(LocalContentColor provides contentColor) { content() } }
}
