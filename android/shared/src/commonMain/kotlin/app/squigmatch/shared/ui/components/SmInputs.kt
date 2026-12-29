package app.squigmatch.shared.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.match.clampEntry
import app.squigmatch.shared.match.formatEntry
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * A number entry in the design system's boxed field: the entry is limited to [range] when the keyboard's Done is pressed or
 * the field loses focus, an unreadable entry goes back to [value], and [onCommit] is called only when the committed number
 * differs. [lockedBy] (a device) makes it a dashed, read-only field. Whole numbers only with [decimals] = 0.
 */
@Composable
fun SmRangeField(
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    decimals: Int = 0,
    unit: String = "",
    enabled: Boolean = true,
    lockedBy: String? = null,
) {
    var text by remember(value, decimals) { mutableStateOf(formatEntry(value, decimals)) }
    val focus = LocalFocusManager.current
    fun commit() {
        // only text the user changed: a value rounded for display is never written back
        if (text == formatEntry(value, decimals)) return
        val v = clampEntry(text, range, integer = decimals == 0)
        if (v != null && v != value) onCommit(v)
        text = formatEntry(v ?: value, decimals)
    }
    val field: @Composable () -> Unit = {
        SmField(
            text, { text = it.take(9) }, if (label == null) modifier else Modifier.fillMaxWidth(),
            unit = unit.trim(), enabled = enabled, locked = lockedBy != null, lockedBy = lockedBy,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (decimals > 0 || range.start < 0) KeyboardType.Decimal else KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { commit(); focus.clearFocus() }),
            onFocusLost = ::commit, onEnter = ::commit,
        )
    }
    if (label == null) field() else SmLabelled(label, modifier) { field() }
}

/**
 * A text search box in the design system's field look. Typing calls [onValueChange] for every change. [onEnter] runs on Enter (a
 * hardware keyboard: pick the first hit), [onEscape] on Escape (clear the search). [hint] is drawn in the empty field (and is the
 * field's spoken name) when there is no [label] caption above it.
 */
@Composable
fun SmSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
    onEnter: (() -> Unit)? = null,
    onEscape: (() -> Unit)? = null,
    hint: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    showClear: Boolean = false,
    focusRequester: FocusRequester? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val field: @Composable () -> Unit = {
        Box(
            Modifier.fillMaxWidth().then(
                if (onEscape == null) Modifier else Modifier.onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onEscape(); true } else false
                },
            ),
        ) {
            SmField(
                value, onValueChange, Modifier.fillMaxWidth(), enabled = enabled, mono = false, align = TextAlign.Start,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), onEnter = onEnter, label = if (label == null) hint else null,   // the caption names the field already (a second name is read twice)
                focusRequester = focusRequester,
                placeholder = hint,
                leading = leadingIcon,
                trailing = if (showClear && value.isNotEmpty() && enabled) {
                    {
                        Box(
                            Modifier.size(d.control - 12.dp).clip(CircleShape)
                                .clickable(role = Role.Button, onClickLabel = "Clear search") { onValueChange("") },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp), tint = t.tx2)
                        }
                    }
                } else null,
            )
        }
    }
    if (label == null) Box(modifier) { field() } else SmLabelled(label, modifier) { field() }
}
