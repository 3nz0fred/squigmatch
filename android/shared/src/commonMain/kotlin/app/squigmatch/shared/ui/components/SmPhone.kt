package app.squigmatch.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

// The phone layout's own pieces (Reference design 2, phone.html): the app bar, the floating action bar, the device
// card, the band picker, a labelled dropdown and the result figure. Stateless; the Android Match screen and the desktop
// render test compose them.

/** The dot that says a device is connected: the "ok" colour with a soft ring. */
@Composable
fun SmLedDot(modifier: Modifier = Modifier, colour: androidx.compose.ui.graphics.Color = LocalSmTokens.current.ok) {
    val t = LocalSmTokens.current
    Box(modifier.size(13.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(13.dp).background(t.okGlow, CircleShape))
        Box(Modifier.size(7.dp).background(colour, CircleShape))
    }
}

/** The connected device in the app bar: a tinted pill with the LED and the name. */
@Composable
fun SmDeviceChip(name: String, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Row(
        modifier.height(30.dp).background(t.acs, RoundedCornerShape(15.dp)).padding(horizontal = 10.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        SmLedDot()
        SmText(name, color = t.onAcs, size = d.small, weight = FontWeight.SemiBold)
    }
}

/** The screen's own top bar: the title, then [chip] and [actions] at the end. Status-bar room is the caller's. */
@Composable
fun SmPhoneBar(
    title: String,
    modifier: Modifier = Modifier,
    chip: (@Composable () -> Unit)? = null,
    /** Stands where the title would (a switch that already says what the screen shows). */
    lead: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (lead != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { lead() }
        else SmText(title, Modifier.weight(1f), size = 22.sp, weight = FontWeight.SemiBold)
        if (chip != null) chip()
        actions()
    }
}

/**
 * The action bar that floats above the bottom navigation: a solid pill with a shadow; Glass only changes its edge.
 * [content] is laid out in a row, 58 dp high.
 */
@Composable
fun SmFloatingBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(29.dp)
    // solid in both materials: the page's cards are not a blur source, so anything see-through here shows their text behind the bar's
    val look = Modifier.clip(shape).background(t.s2, shape).border(1.dp, if (t.glass) t.glassLine else t.line2, shape)
    CompositionLocalProvider(LocalSmPillButtons provides true) {
        Row(
            modifier.fillMaxWidth().shadow(10.dp, shape, ambientColor = t.shadow, spotColor = t.shadow).then(look)
                .heightIn(min = 58.dp).padding(start = 16.dp, end = 7.dp, top = 5.dp, bottom = 5.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content = content,
        )
    }
}

/** A small caption above a control ("Max boost"). */
@Composable
fun SmLabelled(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val t = LocalSmTokens.current
    Column(modifier, Arrangement.spacedBy(4.dp)) {
        SmText(label, color = t.tx2, size = LocalSmDensity.current.small, maxLines = 2)
        content()
    }
}

/** A step's small heading inside a card: the numbered badge and a caption ("Source: what you have"). */
@Composable
fun SmStepLabel(step: Int, text: String, modifier: Modifier = Modifier) {
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        SmStepBadge(step)
        SmText(text, color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small, weight = FontWeight.SemiBold, maxLines = 2)
    }
}

/**
 * A dropdown that looks like a field: a boxed value with an underline and a chevron; the menu opens under it at the same
 * width. [label] (optional) is the caption above it.
 */
@Composable
fun <T> SmDropdown(
    value: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    enabled: Boolean = true,
    leading: (@Composable (T) -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var open by remember { mutableStateOf(false) }
    var widthPx by remember { mutableStateOf(0) }
    val src = remember { MutableInteractionSource() }
    val st = src.smInteraction(enabled)
    val shape = RoundedCornerShape(d.radius)
    val field: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().onSizeChanged { widthPx = it.width }) {
            Row(
                Modifier.fillMaxWidth().height(d.control).alpha(if (enabled) 1f else 0.45f)
                    .smFocusRing(st.focused, d.radius, t.acText)
                    .clip(shape).background(if (st.hovered || st.pressed) t.s3 else t.s2, shape)
                    .drawBehind { drawRect(t.line3, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                    .border(1.dp, t.line2, shape)
                    .clickable(src, null, enabled = enabled, role = Role.DropdownList) { open = true }
                    .semantics { contentDescription = listOfNotNull(label, value).joinToString(": ") }
                    .padding(start = 12.dp, end = 8.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                SmText(value.ifBlank { "Choose" }, Modifier.weight(1f), color = if (value.isBlank()) t.tx2 else t.tx)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(d.icon), tint = t.tx2)
            }
            DropdownMenu(
                expanded = open && enabled, onDismissRequest = { open = false },
                modifier = Modifier.width(with(LocalDensity.current) { widthPx.toDp() }).heightIn(max = 360.dp),
                containerColor = t.s3, shape = RoundedCornerShape(d.radius), border = androidx.compose.foundation.BorderStroke(1.dp, t.line2),
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { SmText(optionLabel(option), maxLines = 2) },
                        leadingIcon = leading?.let { l -> { l(option) } },
                        onClick = { onSelect(option); open = false },
                        modifier = Modifier.defaultMinSize(minHeight = d.target),
                    )
                }
            }
        }
    }
    if (label == null) Box(modifier) { field() } else SmLabelled(label, modifier) { field() }
}

/**
 * The device card of the Fit settings: the connected (or chosen) device's name and how it is connected, with what it can do
 * ("10 bands, 12 dB, Q 0.1 to 10, shelves") under it.
 */
@Composable
fun SmDeviceCard(name: String, modifier: Modifier = Modifier, via: String? = null, detail: String? = null, connected: Boolean = true) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(modifier.fillMaxWidth().background(t.acs, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 9.dp), Arrangement.spacedBy(2.dp)) {
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (connected) SmLedDot()
            SmText(name, Modifier.weight(1f), color = t.onAcs, weight = FontWeight.Bold)
            if (via != null) SmText(via, color = t.onAcs.copy(alpha = 0.85f), size = d.small)
        }
        if (detail != null) SmText(detail, color = t.onAcs.copy(alpha = 0.85f), size = d.small, maxLines = 2)
    }
}

/**
 * The band-count choices in a row: the chosen one is filled, ones the device cannot do are muted and dashed. [placebo]
 * counts are drawn with the warning colour. Every cell is a hit target of the density's size.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmBandPicker(
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: (Int) -> Boolean = { true },
    placebo: (Int) -> Boolean = { false },
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    FlowRow(modifier, Arrangement.spacedBy(4.dp), Arrangement.spacedBy(4.dp)) {
        options.forEach { n ->
            val on = n == selected
            val can = enabled(n)
            val warn = placebo(n)
            val shape = RoundedCornerShape(if (on) d.control / 2 else d.radius)
            val fg = if (on) t.onAc else if (!can) t.tx2 else if (warn) t.warn else t.tx
            val compact = d.target < 48.dp
            Box(
                Modifier.height(d.control).defaultMinSize(minWidth = if (compact) d.control else d.control + 4.dp)
                    .alpha(if (can || on) 1f else 0.4f)
                    .clip(shape)
                    .then(
                        if (on) Modifier.background(t.ac, shape)
                        else if (!can) Modifier.drawBehind {
                            val w = 1.dp.toPx()
                            drawRoundRect(
                                t.line3, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(d.radius.toPx()),
                                style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                            )
                        } else Modifier.background(t.s2, shape).border(1.dp, if (warn) t.warn else t.line2, shape),
                    )
                    .selectable(on, enabled = can, role = Role.RadioButton) { onSelect(n) }
                    .padding(horizontal = if (compact) 7.dp else 12.dp),
                contentAlignment = Alignment.Center,
            ) { SmText("$n", color = fg, weight = FontWeight.SemiBold, mono = true) }
        }
    }
}

/** The swap button between Source and Target: a line, then the tinted square button at the end (a 48 dp hit target on a phone). */
@Composable
fun SmSwapRow(onSwap: () -> Unit, modifier: Modifier = Modifier, contentDescription: String = "Swap source and target") {
    val t = LocalSmTokens.current
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(t.line2))
        SmButton(null, onSwap, kind = SmButtonKind.Tonal, icon = Icons.Rounded.SwapVert, contentDescription = contentDescription)
    }
}

/** The result at a glance: a caption, the figure in the mono font ("0.42 dB", "from 1.20"), and a detail line under it. */
@Composable
fun SmResultFigure(caption: String, value: String, modifier: Modifier = Modifier, from: String? = null, detail: String? = null) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(modifier) {
        SmText(caption, color = t.tx2, size = d.small)
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            SmText(value, color = t.acText, size = 28.sp, weight = FontWeight.Medium, mono = true)
            if (from != null) SmText(from, Modifier.padding(bottom = 5.dp), color = t.tx2, size = d.small)
        }
        if (detail != null) SmText(detail, color = t.tx2, size = d.small, maxLines = 2)
    }
}
