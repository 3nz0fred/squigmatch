package app.squigmatch.shared.ui.components

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmFonts
import app.squigmatch.shared.ui.tokens.LocalSmForcedState
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource

/** What a control is doing right now: the pointer over it, held down, or the keyboard focus on it. A disabled control is none of these. */
@Immutable
data class SmInteraction(val hovered: Boolean, val pressed: Boolean, val focused: Boolean) {
    companion object { val None = SmInteraction(false, false, false) }
}

/** The state of the control driven by this source, merged with a forced state (the gallery uses that to draw hover and so on without a pointer). */
@Composable
fun MutableInteractionSource.smInteraction(enabled: Boolean = true): SmInteraction {
    val hovered by collectIsHoveredAsState()
    val pressed by collectIsPressedAsState()
    val focused by collectIsFocusedAsState()
    val forced = LocalSmForcedState.current
    if (!enabled) return SmInteraction.None
    return SmInteraction(
        hovered = hovered || pressed || forced?.hover == true || forced?.pressed == true,
        pressed = pressed || forced?.pressed == true,
        focused = focused || forced?.focused == true,
    )
}

/** The keyboard focus ring: 2 dp in the signal colour, one dp clear of the control. Draws outside the bounds, behind the content. */
fun Modifier.smFocusRing(visible: Boolean, radius: Dp, colour: Color, gap: Dp = 1.dp): Modifier =
    if (!visible) this else drawBehind {
        val w = 2.dp.toPx()
        val out = gap.toPx() + w / 2
        drawRoundRect(
            colour, Offset(-out, -out), androidx.compose.ui.geometry.Size(size.width + 2 * out, size.height + 2 * out),
            CornerRadius(radius.toPx() + out), style = Stroke(w),
        )
    }

/** Text in the design's fonts: the text family for words, mono for numbers only. Sentence case is up to the caller. */
@Composable
fun SmText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalSmTokens.current.tx,
    size: TextUnit = LocalSmDensity.current.body,
    weight: FontWeight = FontWeight.Normal,
    mono: Boolean = false,
    maxLines: Int = 1,
    align: TextAlign? = null,
) = Text(
    text, modifier, color = color, fontSize = size, fontWeight = weight, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    fontFamily = LocalSmFonts.current.pick(mono, weight), textAlign = align,
    // the font's normal spacing and close lines (Material's inherited style would add 0.5 sp between letters and 24 sp between lines)
    letterSpacing = 0.sp, lineHeight = size * 1.4f,
)

/**
 * [text] (empty: nothing) in a space that always fits the longest of [room], so that nothing around it moves when the
 * text changes, comes or goes.
 */
@Composable
fun SmReservedText(
    text: String,
    room: List<String>,
    modifier: Modifier = Modifier,
    color: Color = LocalSmTokens.current.tx,
    size: TextUnit = LocalSmDensity.current.body,
    weight: FontWeight = FontWeight.Normal,
) {
    Box(modifier) {
        room.forEach { SmText(it, Modifier.alpha(0f).clearAndSetSemantics {}, size = size, weight = weight, maxLines = 6) }
        if (text.isNotEmpty()) SmText(text, color = color, size = size, weight = weight, maxLines = 6)
    }
}

/** The bubble of a tooltip: a raised panel with a border. */
@Composable
fun SmTipBubble(text: String, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.shadow(4.dp, shape).background(t.s3, shape).border(1.dp, t.line2, shape).padding(horizontal = 8.dp, vertical = 5.dp)) {
        SmText(text, size = LocalSmDensity.current.small, maxLines = 3)
    }
}

/**
 * Shows [text] on hover (desktop) or long press (phone) over the control it is placed in: an invisible layer that
 * fills the parent [Box], so the control keeps its own size, weight and clicks. Nothing is drawn when [text] is null.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxScope.SmTooltipLayer(text: String?) {
    if (text == null) return
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { SmTipBubble(text) },
        state = rememberTooltipState(),
        modifier = Modifier.matchParentSize(),
    ) { Box(Modifier.matchParentSize()) }
}

/** The Haze state of the nearest [SmBackdrop]: what a glass [SmPane] blurs. */
val LocalSmHaze = staticCompositionLocalOf<HazeState?> { null }

/** True when inside an ancestor [SmBackdrop], so nested screens skip drawing a duplicate backdrop. */
val LocalSmHasBackdrop = staticCompositionLocalOf { false }

/** True when inside a dialog: glass [SmPane]s become opaque so background content never bleeds through. */
val LocalSmInDialog = compositionLocalOf { false }

/**
 * The window background. Flat: the window colour. Glass: the window colour under two soft coloured fields (the signal
 * and the tertiary colour, with a light touch of the secondary) that glass panes blur and tint. [blur] false makes
 * the panes a plain tint over the same fields (no live blur), the cheaper Glass. [windowBacked] leaves out the window colour (Glass only; Flat is opaque).
 * When [drawBackdrop] is false or an ancestor [SmBackdrop] is already present, only [content] is drawn.
 */
@Composable
fun SmBackdrop(modifier: Modifier = Modifier, blur: Boolean = true, windowBacked: Boolean = false, drawBackdrop: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    if (!drawBackdrop || LocalSmHasBackdrop.current) {
        Box(modifier, content = content)
        return
    }
    val t = LocalSmTokens.current
    val haze = remember { HazeState() }
    Box(modifier) {
        // [windowBacked]: the window itself paints the base colour (a transparent window over Mica), so only the fields are drawn
        val back = Modifier.matchParentSize().then(if (windowBacked && t.glass) Modifier else Modifier.background(t.bg))
        if (t.glass) {
            Box((if (blur) back.hazeSource(haze) else back).drawWithCache {
                // the three coloured fields as brushes made once per size, not per frame
                class Field(val brush: Brush, val centre: Offset, val rx: Float, val ratio: Float)
                fun field(colour: Color, cx: Float, cy: Float, rx: Float, ry: Float) =
                    Field(Brush.radialGradient(0f to colour, 0.62f to Color.Transparent, center = Offset(cx, cy), radius = rx), Offset(cx, cy), rx, ry / rx)
                val d = density
                val fields = listOf(
                    field(t.washA, size.width * 0.12f, size.height * 0.08f, 900 * d, 620 * d),
                    field(t.washB, size.width * 0.92f, size.height * 0.92f, 900 * d, 700 * d),
                    field(t.washC, size.width * 0.60f, size.height * 0.40f, 700 * d, 500 * d),
                )
                onDrawBehind { for (f in fields) scale(1f, f.ratio, pivot = f.centre) { drawCircle(f.brush, f.rx, f.centre) } }
            })
        } else Box(back)
        CompositionLocalProvider(
            LocalSmHasBackdrop provides true,
            LocalSmHaze provides (if (t.glass && blur) haze else null),
        ) { content() }
    }
}

/** The glass pane look: a blur of the backdrop behind it, tinted with the panel colour at the glass alpha. */
@Composable
fun Modifier.smGlass(): Modifier {
    val t = LocalSmTokens.current
    val haze = LocalSmHaze.current
    val style = remember(t.glassFill) {
        HazeBlurStyle {
            blurRadius(28.dp)
            backgroundColor(Color.Transparent)
            colorEffects(listOf(HazeColorEffect.tint(t.glassFill)))
            fallbackColorEffect(HazeColorEffect.tint(t.glassFill))
        }
    }
    return if (haze != null) hazeBlur(HazeInput.Sources(haze), style) else background(t.glassFill)
}
