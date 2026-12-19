package app.squigmatch.android.ui

import app.squigmatch.shared.match.clampEntry
import app.squigmatch.shared.match.formatEntry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.theme.GlassCard
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge

/** A large rounded card with a title; the content lays out in a column. */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    dot: Color? = null,
    subtitle: String? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        container = container,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dot != null) {
                    androidx.compose.foundation.layout.Box(Modifier.size(12.dp).background(dot, CircleShape))
                    Spacer(Modifier.size(10.dp))
                }
                Column {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            content()
        }
    }
}

/** A read-only dropdown (ExposedDropdownMenu) over [options]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> DropdownField(
    label: String,
    value: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable (T) -> Unit)? = null,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && enabled, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth().inputTopEdge(hasFloatingLabel = value.isNotEmpty()),
        )
        DropdownMenu(
            containerColor = glassTint(MenuDefaults.containerColor),
            expanded = expanded && enabled, onDismissRequest = { expanded = false }, modifier = Modifier.exposedDropdownSize()) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    leadingIcon = leading?.let { l -> { l(option) } },
                    onClick = { onSelect(option); expanded = false },
                )
            }
        }
    }
}

/**
 * A number entry box (the PC app's spin box): type a value and it is limited to [range] when the keyboard's
 * Done is pressed or the box loses focus; an unreadable entry goes back to [value]. [onCommit] is called only
 * when the committed number differs from [value]. Whole numbers only with [decimals] = 0.
 */
@Composable
fun NumberField(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
    decimals: Int = 0,
    unit: String = "",
    enabled: Boolean = true,
    supporting: String? = null,
) {
    var text by remember(value, decimals) { mutableStateOf(formatEntry(value, decimals)) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun commit() {
        val v = clampEntry(text, range, integer = decimals == 0)
        if (v != null && v != value) onCommit(v)
        text = formatEntry(v ?: value, decimals)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(9) },
        label = { Text(label, maxLines = 1) },
        suffix = if (unit.isNotBlank()) ({ Text(unit.trim()) }) else null,
        singleLine = true,
        enabled = enabled,
        supportingText = supporting?.let { { Text(it) } },
        shape = MaterialTheme.shapes.large,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimals > 0 || range.start < 0) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { commit(); focus.clearFocus() }),
        modifier = modifier.inputTopEdge(hasFloatingLabel = text.isNotEmpty()).onFocusChanged {
            if (focused && !it.isFocused) commit()
            focused = it.isFocused
        },
    )
}

@Composable
fun SmallGap() = Spacer(Modifier.height(4.dp))
