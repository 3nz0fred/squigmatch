package app.squigmatch.shared.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import app.squigmatch.shared.match.clampEntry
import app.squigmatch.shared.match.formatEntry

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

/** A text search box in the design system's field look. Typing calls [onValueChange] for every change. */
@Composable
fun SmSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    val field: @Composable () -> Unit = {
        SmField(
            value, onValueChange, Modifier.fillMaxWidth(), enabled = enabled, mono = false, align = TextAlign.Start,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        )
    }
    if (label == null) Box(modifier) { field() } else SmLabelled(label, modifier) { field() }
}
