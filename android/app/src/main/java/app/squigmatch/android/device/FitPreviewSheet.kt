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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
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
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val plan = c.plan
    ModalBottomSheet(
        containerColor = t.s1,
        contentColor = t.tx,
        onDismissRequest = onCancel, sheetState = sheetState,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SmText(planHeading(plan.exact, model), size = 20.sp, weight = FontWeight.SemiBold, maxLines = 2)
            SmText("${c.label} \u2192 ${c.slotName} on ${c.deviceName.ifBlank { model }}", color = t.tx2, size = d.small, maxLines = 3)
            SmText(planSummary(plan.rmsDb, plan.maxDb, plan.maxAtHz), color = t.tx2, size = d.small, maxLines = 3)
            c.note?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 3) }
            val yours = t.sourceCurve
            val device = t.acText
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
                    plan.reasons.forEach { SmText("• $it", size = d.small, maxLines = 3) }
                }
            }
            val eq = plan.eq
            SmText(
                "On the device: " + bandsSummary(eq.bands.size, eq.preamp).replace("·", ", pre-gain"),
                weight = FontWeight.SemiBold,
                maxLines = 2,
            )
            CompactBandList(eq.bands.map { BandLine(it.type, it.fc, it.gain, it.q, it.enabled) })
            SmText(
                "${c.slotName}'s current EQ is backed up first, and the write is read back to check it.",
                color = t.tx2, size = d.small, maxLines = 3,
            )
            HorizontalDivider(color = t.line)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmButton("Write to ${c.slotName}", onWrite, kind = SmButtonKind.Primary, enabled = eq.bands.isNotEmpty())
                SmButton("Open in EQ editor", onOpenInEditor, kind = SmButtonKind.Tonal)
                SmButton("Cancel", onCancel)
            }
        }
    }
}

data class BandLine(val type: String, val fc: Double, val gain: Double, val q: Double, val enabled: Boolean = true)

@Composable
private fun LegendDot(color: Color, text: String, dashed: Boolean) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(if (dashed) 2 else 1) {
                Spacer(Modifier.size(width = if (dashed) 7.dp else 17.dp, height = 3.dp).background(color, RoundedCornerShape(2.dp)))
            }
        }
        Spacer(Modifier.size(6.dp))
        SmText(text, color = t.tx2, size = d.small)
    }
}

/** One row per band: number, type, frequency, gain, Q. */
@Composable
fun CompactBandList(bands: List<BandLine>) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(Modifier.fillMaxWidth()) {
        bands.forEachIndexed { i, b ->
            val tone = if (b.enabled) t.tx else t.tx2
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                SmText("${i + 1}", Modifier.weight(0.1f), color = t.tx2, size = d.small, mono = true)
                SmText(typeName(b.type) + if (b.enabled) "" else " · off", Modifier.weight(0.3f), color = tone, size = d.small)
                SmText(hzText(b.fc), Modifier.weight(0.22f), color = tone, size = d.small, mono = true)
                SmText(String.format(Locale.US, "%+.1f dB", b.gain), Modifier.weight(0.22f), color = tone, size = d.small, mono = true)
                SmText(String.format(Locale.US, "Q %.2f", b.q), Modifier.weight(0.2f), color = tone, size = d.small, mono = true)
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
