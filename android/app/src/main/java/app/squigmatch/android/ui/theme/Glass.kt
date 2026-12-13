package app.squigmatch.android.ui.theme

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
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
data class StyleState(val name: String, val glass: GlassValues?, val dark: Boolean = false, val colourfulness: Int = 1)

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
 * Every text colour drawn on a panel, a strip or the toolbar, as the PC app draws it (style.glass_panel_texts): body,
 * secondary, caption (outline made text-safe), link (primary), warning (tertiary) and error text, the last three made
 * text-safe on the input fill (surfaceContainerHigh) exactly like themes.roles_to_palette.
 */
fun glassPanelTexts(scheme: ColorScheme, dark: Boolean): List<Int> {
    val text = scheme.onSurface.toArgb()
    val fill = scheme.surfaceContainerHigh.toArgb()
    val ink = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    val bandTop = mixColours(scheme.surfaceContainerLow.toArgb(), ink, 0.10)
    val outline = scheme.outline.toArgb()
    val harder = listOf(fill, bandTop).minByOrNull { contrastRatio(outline, it) }!!
    return listOf(
        text, scheme.onSurfaceVariant.toArgb(), textSafe(outline, text, harder),
        textSafe(scheme.primary.toArgb(), text, fill), textSafe(scheme.tertiary.toArgb(), text, fill),
        textSafe(scheme.error.toArgb(), text, fill),
    )
}

/**
 * The panel's fill alpha for [scheme], raised until every text colour of [glassPanelTexts] is readable over every
 * backdrop colour (cap 0.85); a colour that already fails on the plain window is skipped.
 */
fun glassPanelAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = stripAlpha(
    glassPanelTexts(scheme, dark), scheme.surfaceContainerLow.toArgb(),
    glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), scheme.background.toArgb(),
    if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/** A screen or bar container: transparent in Glass (the backdrop shows through), [normal] otherwise. */
fun containerFor(style: StyleState, normal: Color): Color = if (style.isGlass) Color.Transparent else normal

/** The panel tint of [style]: the Glass panel colour (surfaceContainerLow at the safe alpha) in Glass, [normal] otherwise. */
fun tintFor(style: StyleState, normal: Color, scheme: ColorScheme): Color {
    val v = style.glass
    if (!style.isGlass || v == null) return normal
    return scheme.surfaceContainerLow.copy(alpha = glassPanelAlpha(scheme, style.dark, v, style.colourfulness).toFloat())
}

/**
 * The container colour of a separate window (dialog, sheet, menu): the Glass panel colour composited over the window
 * colour, so it is solid (a translucent tint would show the screen behind the window, which Haze cannot blur) and as
 * readable as the panels. Current: [normal].
 */
fun windowTintFor(style: StyleState, normal: Color, scheme: ColorScheme): Color {
    if (!style.isGlass) return normal
    return tintFor(style, normal, scheme).compositeOver(scheme.background)
}

/**
 * The container colour for dialogs, sheets and menus: the frosted tint without blur in Glass, [normal] (the component's
 * own default, as passed) in Current.
 */
@Composable
fun glassTint(normal: Color = MaterialTheme.colorScheme.surfaceContainerLow): Color {
    val style = LocalStyle.current
    val scheme = MaterialTheme.colorScheme
    return remember(style, scheme, normal) { windowTintFor(style, normal, scheme) }
}

/** Like [containerFor] for the current style. */
@Composable
fun glassContainer(normal: Color): Color = containerFor(LocalStyle.current, normal)

/** A top app bar's colours: clear in Glass (the frosted panel from [GlassBar] is behind it), the M3 defaults otherwise. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun glassBarColors(): TopAppBarColors =
    if (LocalStyle.current.isGlass) TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
    else TopAppBarDefaults.topAppBarColors()

/** A top app bar's frosted panel. Current: just [content]. Glass: [content] on a square [GlassSurface]. */
@Composable
fun GlassBar(content: @Composable () -> Unit) {
    if (LocalStyle.current.isGlass) GlassSurface(shape = RectangleShape, barEdge = BarEdge.Bottom, content = content) else content()
}

/** Which inner edge a full-width bar draws (its other sides run off the screen): the bottom of a top bar, the top of a bottom bar. */
enum class BarEdge { Top, Bottom }

/**
 * The solid colour a Glass bar uses when there is no live blur (Android 7-11, where Haze only draws a scrim and list text
 * would show through the title or the labels): the same colour dialogs use. Null when the blur is live, or in Current.
 */
fun barSolidTint(style: StyleState, liveBlur: Boolean, scheme: ColorScheme): Color? =
    if (!style.isGlass || liveBlur) null else windowTintFor(style, scheme.surfaceContainerLow, scheme)

/**
 * A card. Current: exactly the M3 Card the app used (a [container]-coloured card of [shape]). Glass: a [GlassSurface]
 * holding the same column.
 */
@Composable
fun GlassCard(
    modifier: Modifier,
    shape: Shape,
    container: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalStyle.current.isGlass) GlassSurface(modifier, shape) { Column(content = content) }
    else Card(modifier = modifier, shape = shape, colors = CardDefaults.cardColors(containerColor = container), content = content)
}

/** A tappable panel. Current: exactly Surface(onClick = ...). Glass: a [GlassSurface] that is clickable. */
@Composable
fun GlassClickSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape,
    color: Color,
    content: @Composable () -> Unit,
) {
    if (LocalStyle.current.isGlass) {
        // the click sits inside the panel's clip so the ripple follows the shape
        GlassSurface(modifier, shape, color) {
            Box(Modifier.clickable(role = Role.Button, onClick = onClick), propagateMinConstraints = true) { content() }
        }
    }
    else Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, content = content)
}

/** The alpha of a frosted strip (a row of text on the window): every colour a strip carries must read over every blob. */
fun glassStripAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = stripAlpha(
    glassPanelTexts(scheme, dark) + scheme.primary.toArgb(),
    scheme.surfaceContainerLow.toArgb(), glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), scheme.background.toArgb(),
    if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/**
 * A small frosted backing for text that sits straight on the window (the PC app's strips). Current: just [content]
 * (the call site keeps its own modifiers on the content). Glass: [content] on a 6 dp rounded fill of the panel colour,
 * drawn 6 dp x 2 dp outside the content's bounds so the layout is the same as Current's.
 */
@Composable
fun GlassStrip(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val style = LocalStyle.current
    val v = style.glass
    if (!style.isGlass || v == null) { content(); return }
    val scheme = MaterialTheme.colorScheme
    val dark = style.dark
    val level = style.colourfulness
    val alpha = remember(scheme, dark, level) { glassStripAlpha(scheme, dark, v, level).toFloat() }
    Box(modifier.outsetFill(scheme.surfaceContainerLow.copy(alpha = alpha))) {
        content()
    }
}

/** The alpha of the window-coloured pill behind a status label: each colour reads at least min(4.5, its contrast on the plain window) over every blob. */
fun glassStatusPillAlpha(scheme: ColorScheme, dark: Boolean, v: GlassValues, level: Int = 1): Double = statusPillAlpha(
    listOf(scheme.error, scheme.tertiary).map { it.toArgb() }, scheme.background.toArgb(),
    glassBackdrops(scheme, v, glassBackdropPeak(scheme, v, level)), if (dark) v.panelAlphaDark else v.panelAlphaLight,
)

/**
 * A pill behind a status label (an error or warning) that sits on the window. Current: just [content]. Glass: [content]
 * on a 6 dp rounded fill of the window colour (not the panel colour), as the PC app's status pill.
 */
@Composable
fun GlassStatusPill(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val style = LocalStyle.current
    val v = style.glass
    if (!style.isGlass || v == null) { content(); return }
    val scheme = MaterialTheme.colorScheme
    val dark = style.dark
    val level = style.colourfulness
    val alpha = remember(scheme, dark, level) { glassStatusPillAlpha(scheme, dark, v, level).toFloat() }
    Box(modifier.outsetFill(scheme.background.copy(alpha = alpha))) {
        content()
    }
}

/** A 6 dp rounded fill drawn 6 dp (sideways) and 2 dp (up and down) beyond the content, so it takes no layout space. */
private fun Modifier.outsetFill(colour: Color): Modifier = drawBehind {
    val dx = 6.dp.toPx()
    val dy = 2.dp.toPx()
    drawRoundRect(
        colour, topLeft = Offset(-dx, -dy), size = Size(size.width + 2 * dx, size.height + 2 * dy),
        cornerRadius = CornerRadius(6.dp.toPx()),
    )
}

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
    val level = style.colourfulness
    val peak = remember(scheme, level) { glassBackdropPeak(scheme, v, level).toFloat() }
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
        // a Transparent Scaffold has no content colour of its own; without this the text falls back to black
        CompositionLocalProvider(LocalHaze provides hazeState, LocalContentColor provides scheme.onBackground) { content() }
    }
}

/** The elevation shadow Glass draws: none without live blur (a translucent panel would show it through and darken). */
fun shadowFor(liveBlur: Boolean, v: GlassValues): Dp = if (liveBlur) (v.shadowBlurPx / 3).dp else 0.dp

/**
 * A panel. Current: exactly the Surface the app used before ([color], [border] and [contentColor] go straight to it).
 * Glass: the backdrop blurred by blur_px, tinted with the panel colour (always surfaceContainerLow at the safe alpha, so
 * [color] is ignored), with a 1 dp edge that is brighter along the top (an extra [border], such as a selection ring, is drawn over it), and a soft shadow
 * (only where the blur is live). Both styles provide [contentColor] to the content, as Surface does.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    color: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = contentColorFor(color),
    border: BorderStroke? = null,
    barEdge: BarEdge? = null,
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
    val level = style.colourfulness
    val alpha = remember(scheme, dark, level) { glassPanelAlpha(scheme, dark, v, level).toFloat() }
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
    val solid = if (barEdge != null) barSolidTint(style, liveBlur, scheme) else null
    m = if (solid != null) m.background(solid)
        else if (hazeState != null) m.hazeBlur(HazeInput.Sources(hazeState), blurStyle) else m.background(tint)
    // a full-width bar draws only its inner edge, one pixel; a panel keeps its whole edge
    m = if (barEdge == null) m.border(1.dp, Brush.verticalGradient(listOf(top, edge)), panelShape)
    else m.drawBehind {
        if (barEdge == BarEdge.Bottom) drawLine(edge, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), strokeWidth = 1f)
        else drawLine(top, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 1f)
    }
    Box(
        m
            .let { if (border != null) it.border(border, panelShape) else it }
            // what Material3 Surface does: one traversal group, and touches stop here
            .semantics(mergeDescendants = false) { isTraversalGroup = true }
            .pointerInput(Unit) {},
        propagateMinConstraints = true,
    ) { CompositionLocalProvider(LocalContentColor provides contentColor) { content() } }
}
