package app.squigmatch.shared.ui.components

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * A real switch: an outlined track with a small thumb when off; a filled track with a larger thumb when on. The hit
 * area is the density's target high, wider than the track drawn in it. A null [onCheckedChange] draws it only (a row that toggles it handles the press).
 */
@Composable
fun SmSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** The spoken name of a switch that stands alone (a [SmSwitchRow] names itself). */
    contentDescription: String? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val st = interactionSource.smInteraction(enabled)
    val w = d.switchWidth
    val h = d.switchHeight
    val off = h * 0.5f
    val on = h * 0.62f
    val thumbSize by animateDpAsState((if (checked) on else off) + (if (st.pressed) 2.dp else 0.dp), tween(120))
    val centre by animateDpAsState(if (checked) w - h / 2 else h / 2, tween(150))
    val track by animateColorAsState(if (checked) t.ac else t.ac.copy(alpha = 0f), tween(150))
    val edge by animateColorAsState(if (checked) t.acOutline else if (st.hovered) t.tx else t.tx2, tween(120))
    val thumb by animateColorAsState(if (checked) t.onAc else if (st.hovered) t.tx else t.tx2, tween(150))
    val control = if (onCheckedChange != null)
        Modifier.hoverable(interactionSource, enabled).toggleable(checked, interactionSource, null, enabled, Role.Switch, onCheckedChange)
    else Modifier
    Box(
        modifier.width(w).height(maxOf(d.target, h)).alpha(if (enabled) 1f else 0.4f).then(control)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(w, h).smFocusRing(st.focused, h / 2, t.acText)
                .background(track, CircleShape).border(1.5.dp, edge, CircleShape),
        )
        Box(Modifier.align(Alignment.CenterStart).offset(x = centre - thumbSize / 2).size(thumbSize).background(thumb, CircleShape))
    }
}

/** A label (and an optional smaller line under it) with a switch at the end; the whole row toggles. */
@Composable
fun SmSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
    /** Shown when the pointer rests on the label (for a row with no room for [hint]); a screen reader gets it too. */
    tooltip: String? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val compact = d.target < 48.dp
    val src = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().defaultMinSize(minHeight = d.target).hoverable(src, enabled)
            .toggleable(checked, src, null, enabled, Role.Switch, onCheckedChange),
        Arrangement.spacedBy(if (compact) 8.dp else 10.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).then(if (tooltip != null) Modifier.semantics { stateDescription = tooltip } else Modifier)) {
            Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f).padding(vertical = if (compact) 1.dp else 4.dp)) {
                SmText(label, maxLines = 2)
                if (hint != null) SmText(hint, color = t.tx2, size = d.small, maxLines = if (compact) 2 else 4)
            }
            SmTooltipLayer(tooltip)
        }
        SmSwitch(checked, null, enabled = enabled, interactionSource = src)
    }
}
