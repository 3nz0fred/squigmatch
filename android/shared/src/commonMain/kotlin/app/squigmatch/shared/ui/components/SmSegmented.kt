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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val outer = RoundedCornerShape(d.radius + 2.dp)
    Row(
        modifier.height(d.control).alpha(if (enabled) 1f else 0.45f)
            .background(t.s2, outer).border(1.dp, t.line2, outer).padding(horizontal = 3.dp).selectableGroup(),
        Arrangement.spacedBy(2.dp), Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            Segment(i, label, i == selected, enabled, if (equalWidth) Modifier.weight(1f) else Modifier, equalWidth) { onSelect(i) }
        }
    }
}

@Composable
private fun Segment(
    index: Int,
    label: String,
    on: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    equalWidth: Boolean = false,
    onClick: () -> Unit,
) {
    val forced = LocalSmForcedState.current
    CompositionLocalProvider(LocalSmForcedState provides forced?.takeIf { it.only == null || it.only == index }) {
        SegmentBody(label, on, enabled, modifier, equalWidth, onClick)
    }
}

@Composable
private fun SegmentBody(
    label: String,
    on: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    equalWidth: Boolean = false,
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
        modifier.fillMaxHeight().defaultMinSize(minWidth = if (equalWidth) 0.dp else d.target).hoverable(src, enabled)
            .selectable(on, src, null, enabled, Role.RadioButton, onClick)
            .padding(vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxHeight().then(if (equalWidth) Modifier.fillMaxWidth() else Modifier)
                .smFocusRing(st.focused, d.radius - 1.dp, t.acText)
                .then(if (on) Modifier.shadow(1.dp, inner, ambientColor = t.shadow, spotColor = t.shadow) else Modifier)
                .background(animated, inner)
                .then(if (on) Modifier.border(1.dp, t.acText.copy(alpha = 0.35f), inner) else Modifier)
                .padding(horizontal = hPad),
            contentAlignment = Alignment.Center,
        ) { SmText(label, color = fg, weight = if (on) FontWeight.SemiBold else FontWeight.Medium, size = if (equalWidth && d.target > 40.dp) d.small else d.body) }
    }
}
