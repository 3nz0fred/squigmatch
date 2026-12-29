package app.squigmatch.shared.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.smFocusRing
import app.squigmatch.shared.ui.components.smInteraction
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private val CHIP_SPACING = 6.dp

/**
 * Quiet chips that show or hide each curve present in [data] (Target, Source, Source + EQ, EQ, Error). Each has a short
 * line in the curve's colour (dashed for the source, as on the chart). A hidden curve's chip is only outlined, with a
 * grey line and its name struck through.
 *
 * @param hidden keys ([SeriesKey]) of the hidden curves.
 * @param onToggle called with a curve's key when its chip is tapped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChartLegend(
    data: ChartData?,
    colors: ChartColors,
    hidden: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (data == null) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(CHIP_SPACING),
    ) {
        for (series in CHART_SERIES) {
            if (data.curve(series.key) == null) continue
            LegendChip(series.label, colors.forKey(series.key), series.key !in hidden, series.key == SeriesKey.SOURCE) { onToggle(series.key) }
        }
        if (data.hasSpread || SeriesKey.SPREAD in hidden) {
            LegendChip("Spread", colors.label, SeriesKey.SPREAD !in hidden, false) { onToggle(SeriesKey.SPREAD) }
        }
    }
}

/** One legend chip: a toggle whose hit area is the density's target while the pill stays small. */
@Composable
private fun LegendChip(label: String, colour: Color, shown: Boolean, dashed: Boolean, onToggle: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val src = remember { MutableInteractionSource() }
    val st = src.smInteraction()
    val pill = if (d.target > 40.dp) 32.dp else 26.dp
    val shape = RoundedCornerShape(pill / 2)
    Box(
        Modifier.defaultMinSize(minWidth = d.target, minHeight = d.target).hoverable(src)
            .toggleable(shown, src, null, true, Role.Checkbox) { onToggle() },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.height(pill).smFocusRing(st.focused, pill / 2, t.acText)
                .background(if (st.hovered) t.s3 else if (shown) t.s2 else Color.Transparent, shape)
                .border(1.dp, if (shown) Color.Transparent else t.line3, shape)
                .padding(horizontal = 10.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            val line = if (shown) colour else t.line3
            Canvas(Modifier.size(14.dp, 3.dp)) {
                drawLine(
                    line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height,
                    cap = StrokeCap.Butt,
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())) else null,
                )
            }
            CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.merge(TextStyle(textDecoration = if (shown) null else TextDecoration.LineThrough))) {
                SmText(label, color = if (shown) t.tx else t.tx2, size = d.small)
            }
        }
    }
}
