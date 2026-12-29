package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.eq.EQ_BAND_TYPES
import app.squigmatch.shared.eq.EQ_FC_MAX
import app.squigmatch.shared.eq.EQ_FC_MIN
import app.squigmatch.shared.eq.EQ_GAIN_LIMIT
import app.squigmatch.shared.eq.EQ_Q_MAX
import app.squigmatch.shared.eq.EQ_Q_MIN
import app.squigmatch.shared.eq.SharedEqBand
import app.squigmatch.shared.eq.eqInkForArgb
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmKnob
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

@Composable
internal fun EqFaderStrip(
    bands: List<SharedEqBand>,
    selected: Int,
    colours: List<Long>,
    onSelect: (Int) -> Unit,
    onBeginDrag: () -> Unit,
    onGainChange: (Int, Double) -> Unit,
    onEndDrag: () -> Unit,
    onMenu: (Int, Offset) -> Unit = { _, _ -> },
) {
    val t = LocalSmTokens.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // "PK · Q 0.7" on one line where a fader is wide enough for it, else on two
    val oneLine = bands.isNotEmpty() && maxWidth / bands.size >= 68.dp
    // a phone with ten bands leaves about 30 dp each: tighter, so "-2.0" and "10.3k" stay whole
    val tight = bands.isNotEmpty() && maxWidth / bands.size < 40.dp
    val small = if (tight) 9.sp else 10.sp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (tight) 2.dp else 5.dp)) {
        bands.forEachIndexed { i, b ->
            val col = Color(colours.getOrElse(i) { 0xFF60A5FAL })
            val ink = Color(eqInkForArgb(colours.getOrElse(i) { 0xFF60A5FAL }))
            val isSel = i == selected
            val shape = RoundedCornerShape(9.dp)
            var dragGain by remember(i, b.gain) { mutableFloatStateOf(b.gain.toFloat()) }
            val frac = ((dragGain.coerceIn(-15f, 15f) + 15f) / 30f) // 0=bottom, 1=top
            Column(
                Modifier.weight(1f).clip(shape).background(t.s2, shape)
                    .border(if (isSel) 1.5.dp else 1.dp, if (isSel) col else Color.Transparent, shape)
                    .bandMenu { _, at -> onMenu(i, at) }
                    .clickable { onSelect(i) }
                    .padding(vertical = 6.dp, horizontal = if (tight) 0.dp else 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.size(18.dp).background(col, CircleShape), contentAlignment = Alignment.Center) {
                    SmText("${i + 1}", color = ink, size = 10.sp, weight = FontWeight.Bold)
                }
                Box(
                    Modifier.width(26.dp).height(76.dp)
                        .pointerInput(i) {
                            detectVerticalDragGestures(
                                onDragStart = { onSelect(i); onBeginDrag() },
                                onDragEnd = onEndDrag,
                                onDragCancel = onEndDrag,
                                onVerticalDrag = { _, dy ->
                                    val delta = -dy / 76f * 30f
                                    dragGain = (dragGain + delta).coerceIn(-15f, 15f)
                                    onGainChange(i, dragGain.toDouble())
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.width(6.dp).height(76.dp).clip(RoundedCornerShape(3.dp)).background(t.track))
                    Box(Modifier.width(16.dp).height(1.dp).background(t.line3))
                    Box(
                        Modifier.align(Alignment.TopCenter)
                            .padding(top = ((1f - frac) * 64f).dp)
                            .width(20.dp).height(10.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(t.thumb)
                            .border(1.dp, col, RoundedCornerShape(3.dp)),
                    )
                }
                SmText(String.format(Locale.US, "%+.1f", b.gain), size = small, mono = true, maxLines = 1)
                SmText(
                    if (b.fc >= 1000) String.format(Locale.US, "%.1fk", b.fc / 1000) else String.format(Locale.US, "%.0f", b.fc),
                    color = t.tx2, size = small, mono = true, maxLines = 1,
                )
                val q = String.format(Locale.US, "Q%.1f", b.q)
                if (oneLine) SmText("${b.type} \u00b7 $q", color = t.tx2, size = 10.sp, maxLines = 1)
                else {
                    SmText(b.type, color = t.tx2, size = 10.sp, maxLines = 1)
                    SmText(q, color = t.tx2, size = 10.sp, maxLines = 1)
                }
            }
        }
    }
    }
}

@Composable
internal fun EqKnobStrip(
    bands: List<SharedEqBand>,
    selected: Int,
    colours: List<Long>,
    onSelect: (Int) -> Unit,
    onMenu: (Int, Offset) -> Unit = { _, _ -> },
    onGainChange: (Int, Double) -> Unit,
) {
    val t = LocalSmTokens.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        bands.forEachIndexed { i, b ->
            val col = Color(colours.getOrElse(i) { 0xFF60A5FAL })
            val isSel = i == selected
            val shape = RoundedCornerShape(9.dp)
            Column(
                Modifier.weight(1f).clip(shape).background(t.s2, shape)
                    .border(if (isSel) 1.5.dp else 1.dp, if (isSel) col else Color.Transparent, shape)
                    .bandMenu { _, at -> onMenu(i, at) }
                    .clickable { onSelect(i) }
                    .padding(vertical = 5.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SmKnob(
                    value = ((b.gain + 15.0) / 30.0).toFloat().coerceIn(0f, 1f),
                    onValueChange = { onGainChange(i, (it * 30.0 - 15.0)) },
                    modifier = Modifier.size(46.dp),
                    bipolar = true,
                    contentDescription = "Band ${i + 1} gain",
                )
                SmText(String.format(Locale.US, "%+.1f", b.gain), size = 10.sp, mono = true, maxLines = 1)
                SmText(
                    if (b.fc >= 1000) String.format(Locale.US, "%.1fk", b.fc / 1000) else String.format(Locale.US, "%.0f", b.fc),
                    color = t.tx2, size = 10.sp, mono = true, maxLines = 1,
                )
            }
        }
    }
}

/** Editable PEQ filter table (Qt `_on_table_edited` parity!). */
@Composable
internal fun EqEditableTable(
    bands: List<SharedEqBand>,
    selected: Int,
    colours: List<Long>,
    onSelect: (Int) -> Unit,
    onEdit: (Int, (SharedEqBand) -> SharedEqBand) -> Unit,
    onRemove: (Int) -> Unit,
    onMenu: (Int, Offset) -> Unit = { _, _ -> },
) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().border(1.dp, t.line, shape).clip(shape)) {
        Row(
            Modifier.fillMaxWidth().background(t.s2).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmText("#", Modifier.width(24.dp), color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
            SmText("Type", Modifier.width(120.dp), color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
            SmText("Freq (Hz)", Modifier.weight(1f), color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
            SmText("Gain (dB)", Modifier.weight(1f), color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
            SmText("Q", Modifier.weight(1f), color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
            Box(Modifier.width(32.dp))
        }
        bands.forEachIndexed { i, b ->
            val col = Color(colours.getOrElse(i) { 0xFF60A5FAL })
            val ink = Color(eqInkForArgb(colours.getOrElse(i) { 0xFF60A5FAL }))
            Row(
                Modifier.fillMaxWidth()
                    .background(if (i == selected) t.s3 else Color.Transparent)
                    .clickable(role = Role.Button) { onSelect(i) }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp).bandMenu { _, at -> onMenu(i, at) }.background(col, CircleShape), contentAlignment = Alignment.Center) {
                    SmText("${i + 1}", color = ink, size = 10.sp, weight = FontWeight.Bold)
                }
                SmSegmented(
                    EQ_BAND_TYPES,
                    EQ_BAND_TYPES.indexOf(b.type).coerceAtLeast(0),
                    { idx -> onEdit(i) { it.copy(type = EQ_BAND_TYPES[idx]) } },
                    Modifier.width(120.dp),
                )
                SmRangeField(b.fc, EQ_FC_MIN..EQ_FC_MAX, onCommit = { v -> onEdit(i) { it.copy(fc = v) } }, decimals = 0, unit = "Hz", modifier = Modifier.weight(1f))
                SmRangeField(b.gain, -EQ_GAIN_LIMIT..EQ_GAIN_LIMIT, onCommit = { v -> onEdit(i) { it.copy(gain = v) } }, decimals = 2, unit = "dB", modifier = Modifier.weight(1f))
                SmRangeField(b.q, EQ_Q_MIN..EQ_Q_MAX, onCommit = { v -> onEdit(i) { it.copy(q = v) } }, decimals = 2, modifier = Modifier.weight(1f))
                SmButton(null, { onRemove(i) }, icon = Icons.Rounded.Close, contentDescription = "Remove band ${i + 1}")
            }
        }
    }
}

/** Log-mapped Freq / linear Gain / log-mapped Q knobs for the selected band. */
@Composable
internal fun EqSelectedBandKnobs(
    band: SharedEqBand,
    /** The band's own colour, on the knob arcs. */
    colour: Color? = null,
    onEdit: ((SharedEqBand) -> SharedEqBand) -> Unit,
) {
    val freqNorm = ((ln(band.fc / EQ_FC_MIN) / ln(EQ_FC_MAX / EQ_FC_MIN))).toFloat().coerceIn(0f, 1f)
    val gainNorm = ((band.gain + 15.0) / 30.0).toFloat().coerceIn(0f, 1f)
    val qNorm = ((ln(band.q / EQ_Q_MIN) / ln(EQ_Q_MAX / EQ_Q_MIN))).toFloat().coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        KnobCell("Frequency", colour, freqNorm, { n -> onEdit { it.copy(fc = EQ_FC_MIN * (EQ_FC_MAX / EQ_FC_MIN).pow(n.toDouble())) } }) {
            SmRangeField(band.fc, EQ_FC_MIN..EQ_FC_MAX, { v -> onEdit { it.copy(fc = v) } }, decimals = 0, unit = "Hz", modifier = Modifier.fillMaxWidth())
        }
        KnobCell("Gain", colour, gainNorm, { n -> onEdit { it.copy(gain = (n * 30.0 - 15.0)) } }, bipolar = true) {
            SmRangeField(band.gain, -EQ_GAIN_LIMIT..EQ_GAIN_LIMIT, { v -> onEdit { it.copy(gain = v) } }, decimals = 1, unit = "dB", modifier = Modifier.fillMaxWidth())
        }
        KnobCell("Width (Q)", colour, qNorm, { n -> onEdit { it.copy(q = EQ_Q_MIN * (EQ_Q_MAX / EQ_Q_MIN).pow(n.toDouble())) } }) {
            SmRangeField(band.q, EQ_Q_MIN..EQ_Q_MAX, { v -> onEdit { it.copy(q = v) } }, decimals = 2, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.KnobCell(
    label: String,
    colour: Color?,
    value: Float,
    onValueChange: (Float) -> Unit,
    bipolar: Boolean = false,
    field: @Composable () -> Unit,
) {
    val t = LocalSmTokens.current
    Column(
        Modifier.weight(1f).background(t.s2, RoundedCornerShape(10.dp)).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SmText(label, color = t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
        SmKnob(value = value, onValueChange = onValueChange, modifier = Modifier.size(58.dp), bipolar = bipolar, colour = colour, contentDescription = label)
        field()
    }
}
