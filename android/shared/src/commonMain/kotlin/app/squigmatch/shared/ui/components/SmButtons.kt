package app.squigmatch.shared.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** Primary is the one action that matters on a screen (the signal fill); Tonal is a quieter accent; Plain is the neutral key. */
enum class SmButtonKind { Plain, Primary, Tonal }

private val Fade = tween<Color>(durationMillis = 110)

/**
 * A key: always a fill, a border and a hover. [text] null makes an icon button (a square). [kind] sets the look; a
 * disabled button drops its accent and is clearly muted. [tooltip] also shows while disabled.
 */
@Composable
fun SmButton(
    text: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: SmButtonKind = SmButtonKind.Plain,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    tooltip: String? = null,
    /** The spoken name: an icon-only button's (defaults to the tooltip), or the full name of a button whose visible label is short ("Edit EQ": "Edit in the EQ editor"). */
    contentDescription: String? = text ?: tooltip,
    /** A larger label for the one big action of a screen (Fit EQ); the density's body size when null. */
    textSize: TextUnit? = null,
    /** Space at each end of the label; the density's usual when null (a row of short numbers needs less). */
    horizontalPadding: Dp? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val st = interactionSource.smInteraction(enabled)
    val look = if (enabled) kind else SmButtonKind.Plain
    val fill = when (look) {
        SmButtonKind.Plain -> if (st.pressed) t.s4 else if (st.hovered) t.s3 else t.s2
        SmButtonKind.Primary -> if (st.pressed) t.acPressed else if (st.hovered) t.acHover else t.ac
        SmButtonKind.Tonal -> if (st.pressed) t.acsPressed else if (st.hovered) t.acsHover else t.acs
    }
    val fg = when (look) {
        SmButtonKind.Plain -> if (enabled) t.tx else t.tx2
        SmButtonKind.Primary -> t.onAc
        SmButtonKind.Tonal -> t.onAcs
    }
    val shape = RoundedCornerShape(d.radius)
    val animated by animateColorAsState(fill, Fade)
    // light themes: the tonal fill is pale, so it gets a fine edge in the signal colour to still look pressable
    val border = when {
        look == SmButtonKind.Plain -> Brush.verticalGradient(listOf(t.line2, t.line2, t.line3))
        look == SmButtonKind.Tonal && !t.dark -> SolidColor(t.acText.copy(alpha = 0.30f))
        else -> null
    }
    Box(
        modifier
            .smFocusRing(st.focused, d.radius, t.acText)
            .height(d.control)
            .then(if (text == null) Modifier.width(d.control) else Modifier.defaultMinSize(minWidth = d.control))
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(animated, shape)
            .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
            .hoverable(interactionSource, enabled)
            .clickable(interactionSource, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null && contentDescription != text) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            // a disabled control says why (its tooltip: "Phase 7") to a screen reader too
            .then(if (!enabled && tooltip != null) Modifier.semantics { stateDescription = tooltip } else Modifier),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = false,
    ) {
        Row(
            Modifier.padding(horizontal = horizontalPadding ?: if (text == null) 0.dp else if (d.target > 40.dp) 18.dp else 12.dp),
            Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(d.icon), tint = fg)
            if (text != null) SmText(text, color = fg, weight = FontWeight.Medium, size = textSize ?: d.body)
        }
        SmTooltipLayer(tooltip)
    }
}

/**
 * A small label: a pill with an optional icon. With [onClick] it is pressable (a filter chip: [selected] tints it) and
 * its hit area grows to the density's target while the pill stays small.
 */
@Composable
fun SmChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val st = interactionSource.smInteraction(enabled && onClick != null)
    val fill = when {
        selected -> if (st.pressed) t.acsPressed else if (st.hovered) t.acsHover else t.acs
        st.pressed -> t.s4
        st.hovered -> t.s3
        else -> t.s2
    }
    val fg = if (selected) t.onAcs else if (st.hovered) t.tx else t.tx2
    val pill = if (d.target > 40.dp) 32.dp else 24.dp
    val shape = RoundedCornerShape(pill / 2)
    val animated by animateColorAsState(fill, Fade)
    val pillModifier = Modifier
        .height(pill).alpha(if (enabled) 1f else 0.5f)
        .smFocusRing(st.focused, pill / 2, t.acText)
        .background(animated, shape)
        .then(if (selected && !t.dark) Modifier.border(1.dp, t.acText.copy(alpha = 0.30f), shape) else Modifier)
        .padding(horizontal = if (icon != null) 8.dp else 10.dp)
    val content: @Composable () -> Unit = {
        Row(pillModifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(15.dp), tint = fg)
            SmText(text, color = fg, size = d.small)
        }
    }
    if (onClick == null) Box(modifier, contentAlignment = Alignment.Center) { content() }
    else Box(
        modifier.defaultMinSize(minHeight = d.target).hoverable(interactionSource, enabled)
            .toggleable(selected, interactionSource, null, enabled, Role.Checkbox) { onClick() },
        contentAlignment = Alignment.Center,
    ) { content() }
}
