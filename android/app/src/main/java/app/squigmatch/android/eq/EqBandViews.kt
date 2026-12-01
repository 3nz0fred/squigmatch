package app.squigmatch.android.eq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.squigmatch.android.chart.logFraction
import app.squigmatch.android.chart.freqAtFraction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Surface
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Views of the bands: the value fields and steppers, the knob cards, the faders and the table.

/** The number as the field shows it, e.g. "2000" for Hz, "+5.6" for dB, "0.70" for Q. */
fun formatHz(v: Double): String = "%.0f".format(v)
fun formatDb(v: Double): String = "%+.1f".format(v)
fun formatQ(v: Double): String = "%.2f".format(v)

/** Text as a decimal, accepting a typographic minus and a decimal comma. */
private fun parseNumber(text: String): Double? =
    text.trim().replace('−', '-').replace(',', '.').replace("+", "").toDoubleOrNull()

/** A value field: shows [value] formatted; a typed value is applied on Done or when the field loses focus. */
@Composable
fun NumberField(
    value: Double,
    format: (Double) -> String,
    onCommit: (Double) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    var text by remember(value) { mutableStateOf(format(value)) }
    fun commit() {
        val parsed = parseNumber(text)
        if (parsed != null && parsed != value) onCommit(parsed) else text = format(value)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        label = { Text(label) },
        textStyle = TextStyle(textAlign = TextAlign.Center, fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit() }),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.onFocusChanged { if (!it.isFocused) commit() },
    )
}

/** Minus, a value field, plus, and the unit. The steps are the caller's (a ratio for Hz, an offset for dB and Q). */
@Composable
fun Stepper(
    label: String,
    value: Double,
    format: (Double) -> String,
    unit: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMinus) { Icon(Icons.Rounded.Remove, "Decrease $label") }
            NumberField(value, format, onCommit, label = unit, modifier = Modifier.weight(1f))
            IconButton(onClick = onPlus) { Icon(Icons.Rounded.Add, "Increase $label") }
        }
    }
}

/** A numbered circle in the band's colour. */
@Composable
fun BandBadge(index: Int, enabled: Boolean, diameter: Dp = 28.dp) {
    val colour = Color(bandColour(index))
    val base = Modifier.size(diameter)
    Box(
        if (enabled) base.background(colour, CircleShape) else base.border(1.5.dp, colour, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "${index + 1}",
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) Color(0xFF101418) else colour,
        )
    }
}

// ---- knob

private const val KNOB_START = 135f
private const val KNOB_SWEEP = 270f

/**
 * A rotary knob drawn on a canvas. [fraction] is its position (0 at the left-bottom stop, 1 at the right).
 * [bipolar] draws the value arc from the centre (0 dB) rather than from the start. Dragging up or down calls
 * [onDelta] with the vertical movement in pixels; double-tap calls [onReset].
 */
@Composable
fun Knob(
    fraction: Float,
    colour: Color,
    bipolar: Boolean,
    diameter: Dp,
    onBegin: () -> Unit,
    onDelta: (Float) -> Unit,
    onEnd: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val pointer = MaterialTheme.colorScheme.onSurface
    val begin by rememberUpdatedState(onBegin)
    val delta by rememberUpdatedState(onDelta)
    val end by rememberUpdatedState(onEnd)
    val reset by rememberUpdatedState(onReset)
    Canvas(
        modifier
            .size(diameter)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { reset() })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { begin() },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                ) { change, drag ->
                    change.consume()
                    delta(drag.y)
                }
            },
    ) {
        val stroke = minOf(this.size.width, this.size.height) * 0.09f
        val inset = stroke / 2f + 2f
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        val topLeft = Offset(inset, inset)
        drawArc(track, KNOB_START, KNOB_SWEEP, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        val f = fraction.coerceIn(0f, 1f)
        val from = if (bipolar) KNOB_START + KNOB_SWEEP / 2f else KNOB_START
        val to = KNOB_START + KNOB_SWEEP * f
        if (abs(to - from) > 0.5f) {
            drawArc(colour, minOf(from, to), abs(to - from), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        val centre = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = arcSize.width / 2f
        val angle = Math.toRadians(KNOB_START.toDouble() + KNOB_SWEEP * f)
        val tip = Offset(
            centre.x + (radius * 0.55f) * kotlin.math.cos(angle).toFloat(),
            centre.y + (radius * 0.55f) * kotlin.math.sin(angle).toFloat(),
        )
        drawLine(pointer, centre, tip, strokeWidth = stroke * 0.5f, cap = StrokeCap.Round)
    }
}

/** A knob's fraction on a log scale between [lo] and [hi]. */
private fun logFrac(v: Double, lo: Double, hi: Double): Float =
    (ln(v / lo) / ln(hi / lo)).toFloat().coerceIn(0f, 1f)

// ---- knob cards

/** One band as a card: badge, bypass, shape, a large gain knob with its value, and small frequency and Q knobs. */
@Composable
fun KnobBandCard(index: Int, band: EqBand, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    val colour = Color(bandColour(index))
    Card(
        modifier = modifier.width(176.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BandBadge(index, band.enabled)
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier.clickable { vm.toggleBypass(index) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = !band.enabled, onCheckedChange = { vm.toggleBypass(index) })
                    Text("Bypass", style = MaterialTheme.typography.labelMedium)
                }
            }
            ShapeDropdown(band.type) { type -> vm.edit(index) { it.copy(type = type) } }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Gain", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Knob(
                    fraction = ((band.gain + GAIN_LIMIT) / (2 * GAIN_LIMIT)).toFloat(),
                    colour = colour, bipolar = true, diameter = 96.dp,
                    onBegin = vm::beginEdit,
                    onDelta = { dy -> vm.edit(index) { it.copy(gain = (it.gain - dy * 0.15).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
                    onEnd = vm::endEdit,
                    onReset = { vm.edit(index) { it.copy(gain = 0.0) } },
                )
                Text(
                    formatDb(band.gain) + " dB",
                    style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Freq (Hz)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Knob(
                        fraction = logFrac(band.fc, FC_MIN, FC_MAX), colour = colour, bipolar = false, diameter = 52.dp,
                        onBegin = vm::beginEdit,
                        onDelta = { dy -> vm.edit(index) { it.copy(fc = (it.fc * 2.0.pow(-dy / 60.0)).coerceIn(FC_MIN, FC_MAX)) } },
                        onEnd = vm::endEdit,
                        onReset = { vm.edit(index) { it.copy(fc = 1000.0) } },
                    )
                    Text(formatHz(band.fc), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Q", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Knob(
                        fraction = logFrac(band.q, Q_MIN, Q_MAX), colour = colour, bipolar = false, diameter = 52.dp,
                        onBegin = vm::beginEdit,
                        onDelta = { dy -> vm.edit(index) { it.copy(q = (it.q * 2.0.pow(-dy / 50.0)).coerceIn(Q_MIN, Q_MAX)) } },
                        onEnd = vm::endEdit,
                        onReset = { vm.edit(index) { it.copy(q = 1.0) } },
                    )
                    Text(formatQ(band.q), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** The band shapes as a compact dropdown. */
@Composable
fun ShapeDropdown(type: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = shapeName(type),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Shape") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().clickable { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            BAND_TYPES.forEach { t ->
                DropdownMenuItem(
                    text = { Text(shapeName(t)) },
                    onClick = { onSelect(t); open = false },
                )
            }
        }
    }
}

// ---- faders

/** Vertical gain faders side by side, one per band, scrolled sideways when there are many. */
@Composable
fun FaderRow(eq: EqState, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        eq.bands.forEachIndexed { i, band -> FaderStrip(i, band, vm) }
    }
}

@Composable
private fun FaderStrip(index: Int, band: EqBand, vm: EqEditorViewModel) {
    val colour = Color(bandColour(index))
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val zero = MaterialTheme.colorScheme.outlineVariant
    val height = 200.dp
    Column(
        Modifier.width(64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BandBadge(index, band.enabled, diameter = 24.dp)
        Text(formatDb(band.gain), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
        var heightPx by remember { mutableStateOf(1f) }
        Canvas(
            Modifier
                .width(40.dp)
                .height(height)
                .onFaderSize { heightPx = it }
                .pointerInput(index) {
                    detectTapGestures(onDoubleTap = { vm.edit(index) { it.copy(gain = 0.0) } })
                }
                .pointerInput(index) {
                    detectDragGestures(
                        onDragStart = { vm.beginEdit() },
                        onDragEnd = { vm.endEdit() },
                        onDragCancel = { vm.endEdit() },
                    ) { change, _ ->
                        change.consume()
                        val g = gainAtRow(change.position.y, heightPx)
                        vm.edit(index) { it.copy(gain = g) }
                    }
                },
        ) {
            val x = size.width / 2f
            drawLine(track, Offset(x, 0f), Offset(x, size.height), strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
            val zeroY = size.height / 2f
            drawLine(zero, Offset(x - 12.dp.toPx(), zeroY), Offset(x + 12.dp.toPx(), zeroY), strokeWidth = 1.5.dp.toPx())
            val thumbY = rowAtGain(band.gain.toFloat(), size.height)
            drawLine(
                colour, Offset(x, zeroY), Offset(x, thumbY),
                strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round,
            )
            drawCircle(colour, radius = 9.dp.toPx(), center = Offset(x, thumbY))
        }
        Text(
            if (band.fc >= 1000) "%.1fk".format(band.fc / 1000) else formatHz(band.fc),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun gainAtRow(y: Float, height: Float): Double {
    val fraction = (y / height).coerceIn(0f, 1f)
    return (GAIN_LIMIT - fraction * 2 * GAIN_LIMIT)
}

private fun rowAtGain(gain: Float, height: Float): Float =
    (GAIN_LIMIT.toFloat() - gain) / (2 * GAIN_LIMIT.toFloat()) * height

/** Reports a view's height in pixels. */
private fun Modifier.onFaderSize(onSize: (Float) -> Unit): Modifier =
    this.onSizeChanged { onSize(it.height.toFloat()) }

// ---- table

/** The bands as rows: number, shape, frequency, gain, Q, bypass, delete. Scrolls sideways on a narrow screen. */
@Composable
fun BandTable(eq: EqState, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HeaderCell("#", 28.dp)
            HeaderCell("Shape", 130.dp)
            HeaderCell("Hz", 92.dp)
            HeaderCell("Gain dB", 92.dp)
            HeaderCell("Q", 84.dp)
            HeaderCell("On", 44.dp)
            HeaderCell("", 44.dp)
        }
        eq.bands.forEachIndexed { i, band ->
            Row(
                Modifier.height(64.dp).background(
                    if (i == eq.selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f) else Color.Transparent,
                ).clickable { vm.select(i) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { BandBadge(i, band.enabled, diameter = 24.dp) }
                Box(Modifier.width(130.dp).padding(end = 6.dp)) { ShapeDropdown(band.type) { t -> vm.edit(i) { it.copy(type = t) } } }
                NumberField(band.fc, ::formatHz, { v -> vm.edit(i) { it.copy(fc = v) } }, "Hz", Modifier.width(92.dp).padding(end = 6.dp))
                NumberField(band.gain, ::formatDb, { v -> vm.edit(i) { it.copy(gain = v) } }, "dB", Modifier.width(92.dp).padding(end = 6.dp))
                NumberField(band.q, ::formatQ, { v -> vm.edit(i) { it.copy(q = v) } }, "Q", Modifier.width(84.dp).padding(end = 6.dp))
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    Checkbox(checked = band.enabled, onCheckedChange = { vm.toggleBypass(i) })
                }
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = { vm.remove(i) }) { Icon(Icons.Rounded.Delete, "Delete band ${i + 1}") }
                }
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, width: Dp) {
    Box(Modifier.width(width).padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
