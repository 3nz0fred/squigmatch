package app.squigmatch.shared.match.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.chart.ChartLegend
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.shared.chart.scaleDb
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Zoom step of the + and - buttons. */
private const val BUTTON_ZOOM = 2f

/** Zoom step of the dB-axis buttons, and how far that axis can be magnified. */
private const val DB_ZOOM_STEP = 1.5f
private const val MAX_DB_ZOOM = 40f

/**
 * The response chart full screen, in a dialog that fills the screen (and so works in landscape too). The top
 * bar has close, zoom in, zoom out and reset; below the chart is the legend.
 *
 * The "dB +" and "dB -" buttons zoom the response chart's level axis (about its middle); Reset undoes both zooms.
 *
 * Gestures: pinch to zoom (1x to 8x, about the fingers' midpoint), two fingers drag to pan along frequency,
 * double tap resets, and one finger still moves the reading cursor. The view can't pan past 20 Hz or 20 kHz.
 *
 * @param data the chart data, or null for an empty surface.
 * @param colors the curve colours in use (overrides applied).
 * @param hidden keys ([app.squigmatch.shared.chart.SeriesKey]) of the hidden curves.
 * @param onToggle called with a curve's key when its legend chip is tapped.
 * @param onDismiss called when the dialog is closed.
 * @param animate false while a fit runs (the live preview steps instead of easing, as in the card's chart).
 */
@Composable
fun FullscreenChart(
    data: ChartData?,
    colors: ChartColors,
    hidden: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
    animate: Boolean = true,
) {
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableStateOf(1f) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(LocalSmTokens.current.bg)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close")
                    SmText(
                        "%.1f\u00d7".format(view.zoom), Modifier.weight(1f).padding(start = 4.dp),
                        size = 16.sp, weight = FontWeight.Medium, mono = true,
                    )
                    SmButton(null, { view = view.transformed(BUTTON_ZOOM, anchor = 0.5f) }, icon = Icons.Rounded.ZoomIn, contentDescription = "Zoom in")
                    SmButton(null, { view = view.transformed(1f / BUTTON_ZOOM, anchor = 0.5f) }, icon = Icons.Rounded.ZoomOut, contentDescription = "Zoom out")
                    SmButton("dB +", { dbZoom = (dbZoom * DB_ZOOM_STEP).coerceAtMost(MAX_DB_ZOOM) }, horizontalPadding = 8.dp)
                    SmButton("dB \u2212", { dbZoom = (dbZoom / DB_ZOOM_STEP).coerceAtLeast(1f) }, horizontalPadding = 8.dp)
                    SmButton(null, { view = FreqWindow.FULL; dbZoom = 1f }, icon = Icons.Rounded.RestartAlt, contentDescription = "Reset zoom")
                }
                ResponseChart(
                    data = data,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    colors = colors,
                    hidden = hidden,
                    freqWindow = view.toPair(),
                    onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                    onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                    dbZoom = dbZoom,
                    onDbScale = { dbZoom = scaleDb(dbZoom, it) },
                    animate = animate,
                )
                ChartLegend(data, colors, hidden, onToggle)
            }
        }
    }
}
