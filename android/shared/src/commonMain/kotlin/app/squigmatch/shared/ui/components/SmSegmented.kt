package app.squigmatch.shared.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmForcedState
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * A segmented choice: a boxed row where the selected segment has the tinted fill. Every segment is its own hit
 * target (the full height of the control); hover, pressed and keyboard focus show per segment.
 */
@Composable
fun SmSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    equalWidth: Boolean = false,
    /** What each option means, on hover or long press; in the order of [options]. */
    tooltips: List<String> = emptyList(),
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val outer = RoundedCornerShape(d.radius + 2.dp)
    Layout(
        content = { options.forEachIndexed { i, label -> Segment(i, label, i == selected, enabled, equalWidth, tooltips.getOrNull(i)) { onSelect(i) } } },
        modifier = modifier.heightIn(min = d.control).alpha(if (enabled) 1f else 0.45f)
            .background(t.s2, outer).border(1.dp, t.line2, outer).padding(horizontal = 3.dp).selectableGroup(),
    ) { segments, c ->
        val gap = 2.dp.roundToPx()
        val rowHeight = d.control.roundToPx()
        val wanted = segments.map { it.maxIntrinsicWidth(rowHeight) }
        val room = if (c.hasBoundedWidth) c.maxWidth else Int.MAX_VALUE
        // no option is ever narrower than it needs or left out: what does not fit beside the others goes on the next row
        val rows = mutableListOf<MutableList<Int>>()
        var used = 0
        wanted.forEachIndexed { i, w ->
            if (rows.isEmpty() || used + gap + w > room) { rows.add(mutableListOf(i)); used = w }
            else { rows.last().add(i); used += gap + w }
        }
        val height = if (rows.size <= 1 && c.hasFixedHeight) c.maxHeight else rowHeight * rows.size.coerceAtLeast(1)
        val height1 = if (rows.size <= 1) height else rowHeight
        // a box made wider than its options need (fillMaxWidth, a set width) shares the room out, so no empty stretch is left at the end;
        // [equalWidth] makes every segment the same width over all the room there is, where each of them fits in that
        val even = equalWidth && rows.size == 1 && c.hasBoundedWidth &&
            (room - gap * (segments.size - 1)) / segments.size >= wanted.max()
        val boxWidth = when {
            rows.size > 1 -> room
            equalWidth && c.hasBoundedWidth -> room
            equalWidth && segments.isNotEmpty() -> wanted.max() * segments.size + gap * (segments.size - 1)
            else -> maxOf(c.minWidth, wanted.sum() + gap * (segments.size - 1).coerceAtLeast(0))
        }
        val widths = IntArray(segments.size)
        rows.forEach { row ->
            val gaps = gap * (row.size - 1)
            if (even || (equalWidth && !c.hasBoundedWidth)) {
                val w = shares((boxWidth - gaps).coerceAtLeast(0), row.size)
                row.forEachIndexed { n, i -> widths[i] = w[n] }
            } else {
                val extra = shares((boxWidth - row.sumOf { wanted[it] } - gaps).coerceAtLeast(0), row.size)
                row.forEachIndexed { n, i -> widths[i] = minOf(wanted[i] + extra[n], room) }
            }
        }
        val placed = segments.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i], height1)) }
        val width = c.constrainWidth(boxWidth)
        layout(width, c.constrainHeight(height)) {
            rows.forEachIndexed { r, row ->
                var x = 0
                for (i in row) { placed[i].placeRelative(x, r * height1); x += placed[i].width + gap }
            }
        }
    }
}

/** [total] pixels in [n] parts that differ by at most one and add up to it. */
private fun shares(total: Int, n: Int): List<Int> = List(n) { total / n + if (it < total % n) 1 else 0 }

@Composable
private fun Segment(
    index: Int,
    label: String,
    on: Boolean,
    enabled: Boolean,
    equalWidth: Boolean = false,
    tooltip: String? = null,
    onClick: () -> Unit,
) {
    val forced = LocalSmForcedState.current
    CompositionLocalProvider(LocalSmForcedState provides forced?.takeIf { it.only == null || it.only == index }) {
        SegmentBody(label, on, enabled, equalWidth, tooltip, onClick)
    }
}

@Composable
private fun SegmentBody(
    label: String,
    on: Boolean,
    enabled: Boolean,
    equalWidth: Boolean = false,
    tooltip: String? = null,
    onClick: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val src = remember { MutableInteractionSource() }
    val st = src.smInteraction(enabled)
    val inner = RoundedCornerShape(d.radius - 1.dp)
    val fill = when {
        on -> if (st.pressed) t.acsPressed else if (st.hovered) t.acsHover else t.acs
        st.pressed -> t.s4
        st.hovered -> t.s3
        else -> Color.Transparent
    }
    val animated by animateColorAsState(fill, tween(110))
    val fg = if (on) t.onAcs else if (st.hovered) t.tx else t.tx2
    val hPad = when {
        equalWidth -> 6.dp
        d.target > 40.dp -> 16.dp
        else -> 11.dp
    }
    // the hit area is the whole height of the control; the pill is inset 3 dp inside it
    Box(
        Modifier.fillMaxHeight().defaultMinSize(minWidth = if (equalWidth) 0.dp else d.target).hoverable(src, enabled)
            .selectable(on, src, null, enabled, Role.RadioButton, onClick)
            .padding(vertical = 3.dp),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true,   // the pill fills the segment the layout gave it
    ) {
        Box(
            Modifier
                .smFocusRing(st.focused, d.radius - 1.dp, t.acText)
                .then(if (on) Modifier.shadow(1.dp, inner, ambientColor = t.shadow, spotColor = t.shadow) else Modifier)
                .background(animated, inner)
                .then(if (on) Modifier.border(1.dp, t.acText.copy(alpha = 0.35f), inner) else Modifier)
                .padding(horizontal = hPad),
            contentAlignment = Alignment.Center,
        ) { SmText(label, color = fg, weight = if (on) FontWeight.SemiBold else FontWeight.Medium, size = if (equalWidth && d.target > 40.dp) d.small else d.body) }
        SmTooltipLayer(tooltip)
    }
}
