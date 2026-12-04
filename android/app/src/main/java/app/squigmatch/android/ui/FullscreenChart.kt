package app.squigmatch.android.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.material3.TextButton
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.chart.ChartLegend
import app.squigmatch.android.chart.FreqWindow
import app.squigmatch.android.chart.ResponseChart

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
 * @param hidden keys ([app.squigmatch.android.chart.SeriesKey]) of the hidden curves.
 * @param onToggle called with a curve's key when its legend chip is tapped.
 * @param onDismiss called when the dialog is closed.
 */
@Composable
fun FullscreenChart(
    data: ChartData?,
    colors: ChartColors,
    hidden: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableStateOf(1f) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
                    Text(
                        "%.1f×".format(view.zoom),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    IconButton(onClick = { view = view.transformed(BUTTON_ZOOM, anchor = 0.5f) }) {
                        Icon(Icons.Rounded.ZoomIn, "Zoom in")
                    }
                    IconButton(onClick = { view = view.transformed(1f / BUTTON_ZOOM, anchor = 0.5f) }) {
                        Icon(Icons.Rounded.ZoomOut, "Zoom out")
                    }
                    TextButton(onClick = { dbZoom = (dbZoom * DB_ZOOM_STEP).coerceAtMost(MAX_DB_ZOOM) }) { Text("dB +") }
                    TextButton(onClick = { dbZoom = (dbZoom / DB_ZOOM_STEP).coerceAtLeast(1f) }) { Text("dB −") }
                    IconButton(onClick = { view = FreqWindow.FULL; dbZoom = 1f }) {
                        Icon(Icons.Rounded.RestartAlt, "Reset zoom")
                    }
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
                )
                ChartLegend(data, colors, hidden, onToggle)
            }
        }
    }
}
