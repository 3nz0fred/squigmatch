package app.squigmatch.android.device

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.theme.buttonSheen
import app.squigmatch.android.ui.theme.glassTint
import java.util.Locale

/**
 * Before every write: what the device will really store. A heading ("Ready to write" or "Fitted to the <model>'s
 * limits"), how close it is, a chart of "Your EQ" against "On the device", the reasons for any change, the bands, the
 * backup note, and Write / Open in EQ editor / Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun FitPreviewSheet(
    c: PlanUi,
    model: String,
    onWrite: () -> Unit,
    onOpenInEditor: () -> Unit,
    onCancel: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val plan = c.plan
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onCancel, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(planHeading(plan.exact, model), style = MaterialTheme.typography.headlineSmall)
            Text(
                planSummary(plan.rmsDb, plan.maxDb, plan.maxAtHz),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val yours = MaterialTheme.colorScheme.tertiary
            val device = MaterialTheme.colorScheme.primary
            DeviceChart(
                freqs = plan.freqs,
                lines = listOf(
                    CurveLine(plan.originalDb, yours, dashed = true, width = 2.dp, label = "Your EQ"),
                    CurveLine(plan.deviceDb, device, label = "On the device"),
                ),
                height = 190.dp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendDot(yours, "Your EQ", dashed = true)
                LegendDot(device, "On the device", dashed = false)
            }
            if (plan.reasons.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    plan.reasons.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
            }
            val eq = plan.eq
            Text(
                "On the device: " + bandsSummary(eq.bands.size, eq.preamp).replace("·", ", pre-gain"),
                style = MaterialTheme.typography.titleSmall,
            )
            CompactBandList(eq.bands.map { BandLine(it.type, it.fc, it.gain, it.q, it.enabled) })
            Text(
                "${c.slotName}'s current EQ is backed up first, and the write is read back to check it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onWrite, enabled = eq.bands.isNotEmpty(), modifier = Modifier.buttonSheen(enabled = eq.bands.isNotEmpty())) { Text("Write to ${c.slotName}") }
                FilledTonalButton(onClick = onOpenInEditor) { Text("Open in EQ editor") }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

data class BandLine(val type: String, val fc: Double, val gain: Double, val q: Double, val enabled: Boolean = true)

@Composable
private fun LegendDot(color: Color, text: String, dashed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(if (dashed) 2 else 1) {
                Spacer(Modifier.size(width = if (dashed) 7.dp else 17.dp, height = 3.dp).background(color, MaterialTheme.shapes.extraSmall))
            }
        }
        Spacer(Modifier.size(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One row per band: number, type, frequency, gain, Q. */
@Composable
fun CompactBandList(bands: List<BandLine>) {
    Column(Modifier.fillMaxWidth()) {
        bands.forEachIndexed { i, b ->
            val tone = if (b.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.1f))
                Text(typeName(b.type) + if (b.enabled) "" else " · off", style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.3f))
                Text(hzText(b.fc), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(String.format(Locale.US, "%+.1f dB", b.gain), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(String.format(Locale.US, "Q %.2f", b.q), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.2f))
            }
        }
    }
}

fun typeName(type: String): String = when (type) {
    "LSC" -> "Low shelf"
    "HSC" -> "High shelf"
    "PK" -> "Peak"
    else -> type
}
