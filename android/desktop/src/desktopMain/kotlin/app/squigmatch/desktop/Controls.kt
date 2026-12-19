package app.squigmatch.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

val LocalTokens = compositionLocalOf<Tokens> { error("no Tokens") }

/** A bundled text style: Segoe UI Variable (system), sentence case. */
@Composable
fun UiText(
    text: String, modifier: Modifier = Modifier, color: Color = LocalTokens.current.tx, size: Float = 13f,
    weight: FontWeight = FontWeight.Normal, mono: Boolean = false, maxLines: Int = 1, align: TextAlign? = null,
) = Text(
    text, modifier, color = color, fontSize = size.sp, fontWeight = weight, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    fontFamily = Fonts.of(mono, weight), textAlign = align,
)

/** An icon at 18 dp, tinted [tint] (the current content colour by default). Icons are the Material Rounded set. */
@Composable
fun UiIcon(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = LocalTokens.current.tx) =
    Icon(icon, contentDescription = null, modifier = modifier.size(18.dp), tint = tint)

enum class BtnKind { Normal, Primary, Tonal }

/** A pressable button: fill, border, hover tone; optional tooltip (also shown while disabled). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Btn(
    text: String?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, kind: BtnKind = BtnKind.Normal,
    glyph: String? = null, tooltip: String? = null, width: Int? = null,
) {
    val t = LocalTokens.current
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val (fill, hoverFill, fg, border) = when (if (enabled) kind else BtnKind.Normal) {   // a disabled primary or tonal button is muted, no accent
        BtnKind.Normal -> listOf(t.s2, t.s3, t.tx, t.line2)
        BtnKind.Primary -> listOf(t.ac, t.acHover, t.onAc, Color.Transparent)
        BtnKind.Tonal -> listOf(t.acs, t.acs.copy(alpha = 0.85f).compositeOver(t.s3), t.onAcs, Color.Transparent)
    }
    val shape = RoundedCornerShape(7.dp)
    val body: @Composable () -> Unit = {
        Row(
            modifier
                .height(30.dp).then(if (text == null) Modifier.width(30.dp) else if (width != null) Modifier.width(width.dp) else Modifier)
                .alpha(if (enabled) 1f else 0.55f)
                .clip(shape)
                .background(if (hover && enabled) hoverFill else fill, shape)
                .border(BorderStroke(1.dp, border), shape)
                .hoverable(src)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = if (text == null) 0.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            glyph?.let { UiText(it, color = if (enabled) fg else t.tx2, size = 14f) }
            text?.let { UiText(it, color = if (enabled) fg else t.tx2, size = 12.5f, weight = FontWeight.Medium) }
        }
    }
    if (tooltip != null) TooltipArea(tooltip = { Tip(tooltip) }) { body() } else body()
}

private fun Color.compositeOver(under: Color): Color {
    val a = alpha
    return Color(red * a + under.red * (1 - a), green * a + under.green * (1 - a), blue * a + under.blue * (1 - a), 1f)
}

@Composable
fun Tip(text: String) {
    val t = LocalTokens.current
    Box(Modifier.shadow(4.dp, RoundedCornerShape(6.dp)).background(t.s3, RoundedCornerShape(6.dp)).border(1.dp, t.line2, RoundedCornerShape(6.dp)).padding(8.dp, 5.dp)) {
        UiText(text, size = 12f)
    }
}

/** Segmented control: the selected segment has a tinted fill. */
@Composable
fun Seg(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val t = LocalTokens.current
    Row(
        modifier.background(t.s2, RoundedCornerShape(9.dp)).border(1.dp, t.line2, RoundedCornerShape(9.dp)).padding(3.dp)
            .alpha(if (enabled) 1f else 0.45f),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, label ->
            val src = remember { MutableInteractionSource() }
            val hover by src.collectIsHoveredAsState()
            val on = i == selected
            Box(
                Modifier.height(26.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (on) t.acs else if (hover && enabled) t.s3 else Color.Transparent)
                    .hoverable(src).clickable(enabled = enabled) { onSelect(i) }.padding(horizontal = 11.dp),
                contentAlignment = Alignment.Center,
            ) { UiText(label, color = if (on) t.onAcs else if (hover) t.tx else t.tx2, size = 12.5f, weight = if (on) FontWeight.SemiBold else FontWeight.Medium) }
        }
    }
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Box(modifier.height(24.dp).background(t.s2, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        UiText(text, color = t.tx2, size = 12f)
    }
}

/** A real switch: outlined track with a small thumb when off, filled with a big thumb when on. */
@Composable
fun Switch(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val t = LocalTokens.current
    val track by animateColorAsState(if (on) t.ac else Color.Transparent)
    val thumb by animateColorAsState(if (on) t.onAc else t.tx2)
    val borderCol = if (on) t.ac else t.tx2
    Box(
        modifier.size(40.dp, 22.dp).alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(11.dp))
            .background(track).border(1.5.dp, borderCol, RoundedCornerShape(11.dp))
            .clickable(enabled = enabled) { onChange(!on) },
    ) {
        val d = if (on) 13.dp else 11.dp
        Box(
            Modifier.padding(start = if (on) 21.dp else 4.dp, top = if (on) 3.dp else 4.dp).size(d).background(thumb, CircleShape),
        )
    }
}

/** Label with an optional small description and a switch, as a settings row. */
@Composable
fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit, hint: String? = null, enabled: Boolean = true) {
    val t = LocalTokens.current
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            UiText(label, size = 13f, maxLines = 2)
            hint?.let { UiText(it, color = t.tx2, size = 11.5f, maxLines = 2) }
        }
        Switch(on, onChange, enabled = enabled)
    }
}

/** A boxed field with an underline; commits the number on Enter or when it loses focus. [locked] draws it dashed and read-only. */
@Composable
fun NumField(
    value: Double, onCommit: (Double) -> Unit, modifier: Modifier = Modifier, unit: String = "", decimals: Int = 0,
    locked: Boolean = false, lockNote: String? = null, signed: Boolean = false,
) {
    val t = LocalTokens.current
    fun fmt(v: Double) = String.format(Locale.US, if (signed) "%+.${decimals}f" else "%.${decimals}f", v)
    var text by remember(value) { mutableStateOf(fmt(value)) }
    var focused by remember { mutableStateOf(false) }
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    fun commit() { text.trim().replace(',', '.').toDoubleOrNull()?.let { if (it != value) onCommit(it) } ?: run { text = fmt(value) } }
    val shape = RoundedCornerShape(7.dp)
    val body: @Composable () -> Unit = {
        Row(
            modifier.height(30.dp)
                .then(if (locked) Modifier.border(1.dp, t.line3.copy(alpha = 0.6f), shape) else Modifier
                    .background(if (hover || focused) t.s3 else t.s2, shape)
                    .border(1.dp, if (focused) t.ac else t.line2, shape)
                    .drawBehind { drawRect(if (focused) t.ac else t.line3, Offset(6f, size.height - 2f), Size(size.width - 12f, 2f)) })
                .hoverable(src).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End,
        ) {
            if (locked) {
                UiIcon(Icons.Rounded.Lock, tint = t.tx2); Box(Modifier.width(4.dp))
                UiText(text, color = t.tx2, mono = true, size = 12.5f, modifier = Modifier.weight(1f), align = TextAlign.End)
            } else {
                BasicTextField(
                    text, { text = it }, singleLine = true, modifier = Modifier.weight(1f)
                        .onFocusChanged { if (focused && !it.isFocused) commit(); focused = it.isFocused }
                        .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { commit(); true } else false },
                    textStyle = TextStyle(color = t.tx, fontSize = 12.5.sp, fontFamily = Fonts.mono, textAlign = TextAlign.End),
                    cursorBrush = SolidColor(t.ac),
                )
            }
            if (unit.isNotEmpty()) { Box(Modifier.width(6.dp)); UiText(unit, color = t.tx2, size = 12f) }
        }
    }
    if (locked && lockNote != null) @OptIn(ExperimentalFoundationApi::class) TooltipArea(tooltip = { Tip(lockNote) }) { body() } else body()
}

/** A filled-track slider with a round thumb and a tick at the centre (bipolar). Reports while dragging and when released. */
@Composable
fun GlassSlider(
    value: Double, range: ClosedFloatingPointRange<Double>, onChange: (Double) -> Unit, onFinish: (Double) -> Unit,
    modifier: Modifier = Modifier, bipolar: Boolean = true,
) {
    val t = LocalTokens.current
    var width by remember { mutableStateOf(1) }
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val frac = ((value - range.start) / (range.endInclusive - range.start)).toFloat().coerceIn(0f, 1f)
    val startFrac = if (bipolar) ((0.0 - range.start) / (range.endInclusive - range.start)).toFloat() else 0f
    val thumbR = 10f
    fun valueAt(x: Float): Double {
        val f = ((x - thumbR) / (width - 2 * thumbR)).coerceIn(0f, 1f)
        return range.start + f * (range.endInclusive - range.start)
    }
    Box(
        modifier.height(22.dp).onSizeChanged { width = it.width.coerceAtLeast(1) }.hoverable(src)
            .pointerInput(range) {
                var last = value
                detectDragGestures(onDragEnd = { onFinish(last) }, onDragCancel = { onFinish(last) }) { change, _ ->
                    change.consume(); last = valueAt(change.position.x); onChange(last)
                }
            }
            .pointerInput(range) { detectTapGestures { p -> val v = valueAt(p.x); onChange(v); onFinish(v) } }
            .drawBehind {
                val d = density
                val usable = size.width - 2 * thumbR * d
                val x0 = thumbR * d
                val cy = size.height / 2
                drawRoundRect(t.track, Offset(x0, cy - 2 * d), Size(usable, 4 * d), CornerRadius(2 * d))
                val a = x0 + usable * minOf(startFrac, frac); val b = x0 + usable * maxOf(startFrac, frac)
                drawRoundRect(t.ac, Offset(a, cy - 2 * d), Size(b - a, 4 * d), CornerRadius(2 * d))
                if (bipolar) drawRoundRect(t.line3, Offset(x0 + usable * startFrac - d, cy - 5 * d), Size(2 * d, 10 * d), CornerRadius(d))
                val cx = x0 + usable * frac
                drawCircle(Color.Black.copy(alpha = 0.35f), thumbR * d, Offset(cx, cy + d))
                drawCircle(t.line2, thumbR * d + d, Offset(cx, cy))
                drawCircle(t.thumb, thumbR * d, Offset(cx, cy))
                drawCircle(t.ac, (if (hover) 6f else 5f) * d, Offset(cx, cy))
            },
    )
}

/** A numbered step badge (1, 2, 3...). */
@Composable
fun StepBadge(n: Int) {
    val t = LocalTokens.current
    Box(Modifier.size(22.dp).background(t.acs, CircleShape), contentAlignment = Alignment.Center) {
        UiText("$n", color = t.onAcs, size = 11.5f, weight = FontWeight.Bold)
    }
}

@Composable
fun RowScope.Spacer1() = Box(Modifier.weight(1f))
