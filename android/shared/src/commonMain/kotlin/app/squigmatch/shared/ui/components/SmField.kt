package app.squigmatch.shared.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmFonts
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import androidx.compose.ui.text.font.FontWeight

/**
 * A boxed field with an underline, for a number and its unit ("12.0 dB"). [locked] is a value set by a device: dashed,
 * read-only, with a lock icon, and the tooltip "Set by [lockedBy]". Numbers use the mono font unless [mono] is false.
 */
@Composable
fun SmField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    unit: String = "",
    enabled: Boolean = true,
    locked: Boolean = false,
    lockedBy: String? = null,
    mono: Boolean = true,
    align: TextAlign = TextAlign.End,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onFocusLost: (() -> Unit)? = null,
    onEnter: (() -> Unit)? = null,
    keyboardActions: KeyboardActions = KeyboardActions(onDone = { onEnter?.invoke() }),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    /** What a screen reader calls the field (its visible caption sits outside it). */
    label: String? = null,
    /** Asks for the focus (a dialog's first field). */
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    /** Optional placeholder drawn inside the empty field (aligned with the text input). */
    placeholder: String? = null,
    /** Optional leading icon/content inside the field. */
    leading: (@Composable () -> Unit)? = null,
    /** Optional trailing icon/action inside the field (e.g. a clear button). */
    trailing: (@Composable () -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val st = interactionSource.smInteraction(enabled && !locked)
    val shape = RoundedCornerShape(d.radius)
    val fill by animateColorAsState(if (locked) Color.Transparent else if (st.focused || st.hovered) t.s3 else t.s2, tween(110))
    val edge = if (st.focused) t.acText else t.line2
    val under = if (st.focused) t.acText else t.line3
    val body = modifier
        .height(d.control).defaultMinSize(minWidth = 64.dp)
        .alpha(if (enabled) 1f else 0.45f)
        .clip(shape)
        .then(
            if (locked) Modifier.drawWithCache {
                val w = 1.dp.toPx()
                val dash = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                onDrawBehind {
                    drawRoundRect(t.line3, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(d.radius.toPx()), style = dash)
                }
            } else Modifier.background(fill, shape)
                .drawBehind { drawRect(under, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                .border(if (st.focused) 2.dp else 1.dp, edge, shape),
        )
        .hoverable(interactionSource, enabled && !locked)
    val textStyle = TextStyle(
        color = if (locked) t.tx2 else t.tx, fontSize = d.body, fontFamily = LocalSmFonts.current.pick(mono, FontWeight.Normal),
        textAlign = align,
    )
    var hadFocus by remember { mutableStateOf(false) }
    val lockNote = if (locked && lockedBy != null) "Set by $lockedBy" else if (locked) "Set by the device" else null
    Box(body, propagateMinConstraints = true) {
        Row(Modifier.padding(start = if (leading != null) 8.dp else 10.dp, end = if (trailing != null) 4.dp else 10.dp), Arrangement.End, Alignment.CenterVertically) {
            if (locked) {
                Icon(Icons.Rounded.Lock, "Locked", Modifier.size(15.dp), tint = t.tx2)
                Box(Modifier.width(5.dp))
            }
            if (leading != null) {
                leading()
                Box(Modifier.width(6.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = if (align == TextAlign.Start) Alignment.CenterStart else Alignment.CenterEnd) {
                BasicTextField(
                    value, onValueChange, Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 24.dp)
                        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
                        .then(if (lockNote != null) Modifier.semantics { stateDescription = lockNote } else Modifier)
                        // a commit needs a real focused -> unfocused change, never the first composition
                        .onFocusChanged { if (hadFocus && !it.isFocused && enabled && !locked) onFocusLost?.invoke(); hadFocus = it.isFocused }
                        .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && onEnter != null) { onEnter(); true } else false },
                    enabled = enabled, readOnly = locked, singleLine = true, textStyle = textStyle,
                    cursorBrush = SolidColor(t.acText), keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, interactionSource = interactionSource,
                )
                if (placeholder != null && value.isEmpty()) {
                    SmText(placeholder, Modifier.clearAndSetSemantics {}, color = t.tx2, size = d.body, maxLines = 1, align = align)
                }
            }
            if (unit.isNotEmpty()) {
                Box(Modifier.width(6.dp))
                SmText(unit, color = t.tx2, size = d.small)
            }
            if (trailing != null) {
                Box(Modifier.width(2.dp))
                trailing()
            }
        }
        SmTooltipLayer(lockNote)
    }
}

/**
 * A number in a [SmField] that commits on Enter or when it loses focus (a value that is not a number reverts). [decimals]
 * and [signed] set how it is shown ("+1.5").
 */
@Composable
fun SmNumberField(
    value: Double,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
    unit: String = "",
    decimals: Int = 1,
    signed: Boolean = false,
    enabled: Boolean = true,
    locked: Boolean = false,
    lockedBy: String? = null,
) {
    var text by remember(value, decimals, signed) { mutableStateOf(formatNumber(value, decimals, signed)) }
    fun commit() {
        if (locked || !enabled) return
        when (val r = numberCommit(text, value, decimals, signed)) {
            is NumberCommit.Value -> onCommit(r.value)
            NumberCommit.Revert -> text = formatNumber(value, decimals, signed)
            NumberCommit.None -> {}
        }
    }
    SmField(
        text, { text = it }, modifier, unit, enabled, locked, lockedBy, onFocusLost = ::commit, onEnter = ::commit,
        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
    )
}

/** [value] to [decimals] places, with a "+" for positives when [signed] (and a real minus sign for negatives). */
fun formatNumber(value: Double, decimals: Int, signed: Boolean): String {
    val scale = Math.pow(10.0, decimals.toDouble())
    val r = Math.round(Math.abs(value) * scale) / scale
    val digits = if (decimals == 0) r.toLong().toString() else "%.${decimals}f".format(java.util.Locale.US, r)
    return when {
        value < 0 && r != 0.0 -> "\u2212$digits"
        signed && r != 0.0 -> "+$digits"
        else -> digits
    }
}

/** What leaving a number field means: nothing (the text is as shown), a new value, or put the shown value back (the text is not a number). */
sealed interface NumberCommit {
    data object None : NumberCommit
    data object Revert : NumberCommit
    data class Value(val value: Double) : NumberCommit
}

/** The commit for [text] in a field showing [value]: only text the user changed commits, so a value that was merely rounded for display is never written back. */
fun numberCommit(text: String, value: Double, decimals: Int, signed: Boolean): NumberCommit {
    if (text == formatNumber(value, decimals, signed)) return NumberCommit.None
    val n = text.trim().replace(',', '.').replace('\u2212', '-').toDoubleOrNull() ?: return NumberCommit.Revert
    return if (n == value) NumberCommit.None else NumberCommit.Value(n)
}
