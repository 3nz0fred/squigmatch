package app.squigmatch.android.presets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.android.eq.BandBadge
import app.squigmatch.android.eq.EQ_FORMATS
import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.eq.EqGraph
import app.squigmatch.android.eq.EqGraphActions
import app.squigmatch.android.eq.EqState
import app.squigmatch.android.eq.MAX_BANDS
import app.squigmatch.android.eq.formatDb
import app.squigmatch.android.eq.formatHz
import app.squigmatch.android.eq.formatQ
import app.squigmatch.android.eq.shapeName
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The graph's gestures do nothing here: the preview is read-only. */
private val NoGraphActions = EqGraphActions(
    onSelect = {},
    onBeginEdit = {},
    onEdit = { _, _ -> },
    onEndEdit = {},
    onAddAt = { _, _ -> },
    onBypass = {},
    onDuplicate = {},
    onDelete = {},
    onShape = { _, _ -> },
)

/**
 * The detail sheet for a preset: name, author, the curve (or band table), the stat tiles and the actions.
 * A Discover result shows its preview (not saved) with Save to My Library; library actions show only for
 * presets that are in My Library.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun PresetDetailSheet(
    detail: PresetDetail,
    onDismiss: () -> Unit,
    onOpenInEditor: () -> Unit,
    onSendToDevice: () -> Unit,
    onSaveToLibrary: () -> Unit,
    onFavourite: (PresetDto, Boolean) -> Unit,
    onRename: (PresetDto) -> Unit,
    onDuplicate: (PresetDto) -> Unit,
    onDelete: (PresetDto) -> Unit,
    onShare: (PresetDto) -> Unit,
    onExport: (PresetDto, format: String) -> Unit,
    onCopy: (PresetDto) -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val preset = detail.preset
    val online = detail.online
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

    ModalBottomSheet(
        containerColor = t.s1,
        contentColor = t.tx,
        onDismissRequest = onDismiss, sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SmText(preset?.name ?: online?.name.orEmpty(), size = 20.sp, weight = FontWeight.SemiBold, maxLines = 2)
            val byline = listOf(preset?.author ?: online?.author.orEmpty(), preset?.details ?: online?.details.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (byline.isNotEmpty()) {
                SmText(byline, color = t.tx2, size = d.small, maxLines = 2)
            }

            when {
                detail.busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = t.acText, strokeWidth = 2.dp)
                    SmText("Loading the curve…")
                }
                preset == null -> SmText(
                    "This preset could not be opened. Check the connection and try again.",
                    color = t.bad, maxLines = 3,
                )
                else -> PresetPreview(preset)
            }

            if (preset != null) PresetActions(
                preset = preset,
                inLibrary = detail.inLibrary,
                previewOfOnline = online != null,
                onOpenInEditor = onOpenInEditor,
                onSendToDevice = onSendToDevice,
                onSaveToLibrary = onSaveToLibrary,
                onFavourite = onFavourite,
                onRename = onRename,
                onDuplicate = onDuplicate,
                onDelete = onDelete,
                onShare = onShare,
                onExport = onExport,
                onCopy = onCopy,
            )
        }
    }
}

/** The curve (read-only graph) or the band table, then the stat tiles. */
@Composable
private fun PresetPreview(preset: PresetDto) {
    var showBands by rememberSaveable { mutableStateOf(false) }
    val eq = remember(preset.eq) { presetEqState(preset.eq) }

    SmSegmented(
        options = listOf("Curve", "Bands"),
        selected = if (showBands) 1 else 0,
        onSelect = { showBands = it == 1 },
        modifier = Modifier.fillMaxWidth(),
    )
    if (showBands) {
        BandTable(eq)
    } else {
        EqGraph(
            eq = eq,
            overlay = null,
            showPair = false,
            actions = NoGraphActions,
            modifier = Modifier.fillMaxWidth(),
            readOnly = true,
        )
    }

    StatTiles(preset)
}

@Composable
private fun StatTiles(preset: PresetDto) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val fits = eqFits(preset.eq)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Preamp", "%+.1f dB".format(preset.eq.preamp), Modifier.weight(1f), mono = true)
            StatTile("Filters", enabledFilters(preset.eq).toString(), Modifier.weight(1f), mono = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Fits $MAX_BANDS bands", if (fits) "Yes" else "No", Modifier.weight(1f))
            StatTile("Source", sourceLabel(preset.source), Modifier.weight(1f))
        }
        SmText(
            fitsHint(preset.eq.bands.size),
            color = if (fits) t.tx2 else t.bad,
            size = d.small,
            maxLines = 3,
        )
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, mono: Boolean = false) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shape = RoundedCornerShape(d.radius)
    Column(modifier.background(t.s2, shape).border(1.dp, t.line, shape).padding(12.dp)) {
        SmText(label, color = t.tx2, size = d.small)
        SmText(value, weight = FontWeight.SemiBold, mono = mono)
    }
}

/** One row per band: number, shape, frequency, gain and Q. Bypassed bands are dimmed and marked. */
@Composable
private fun BandTable(eq: EqState) {
    val t = LocalSmTokens.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HeaderCell("", Modifier.size(32.dp))
            HeaderCell("Shape", Modifier.weight(0.34f))
            HeaderCell("Hz", Modifier.weight(0.22f))
            HeaderCell("dB", Modifier.weight(0.22f))
            HeaderCell("Q", Modifier.weight(0.22f))
        }
        HorizontalDivider(color = t.line)
        eq.bands.forEachIndexed { i, band: EqBand ->
            val tone = if (band.enabled) t.tx else t.tx2
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BandBadge(i, band.enabled, diameter = 26.dp)
                Spacer(Modifier.size(8.dp))
                SmText(shapeName(band.type) + if (band.enabled) "" else " · off", Modifier.weight(0.34f), color = tone)
                SmText(formatHz(band.fc), Modifier.weight(0.22f), color = tone, mono = true)
                SmText(formatDb(band.gain), Modifier.weight(0.22f), color = tone, mono = true)
                SmText(formatQ(band.q), Modifier.weight(0.22f), color = tone, mono = true)
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier) {
    SmText(text, modifier, color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small, weight = FontWeight.SemiBold)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetActions(
    preset: PresetDto,
    inLibrary: Boolean,
    previewOfOnline: Boolean,
    onOpenInEditor: () -> Unit,
    onSendToDevice: () -> Unit,
    onSaveToLibrary: () -> Unit,
    onFavourite: (PresetDto, Boolean) -> Unit,
    onRename: (PresetDto) -> Unit,
    onDuplicate: (PresetDto) -> Unit,
    onDelete: (PresetDto) -> Unit,
    onShare: (PresetDto) -> Unit,
    onExport: (PresetDto, format: String) -> Unit,
    onCopy: (PresetDto) -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var exportMenu by remember { mutableStateOf(false) }
    SmButton("Open in editor", onOpenInEditor, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, icon = Icons.Rounded.Tune)
    if (previewOfOnline) {
        SmButton("Save to My Library", onSaveToLibrary, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal, icon = Icons.Rounded.LibraryAdd)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (inLibrary) {
            SmButton(
                if (preset.favourite) "Unfavourite" else "Favourite",
                { onFavourite(preset, !preset.favourite) },
                icon = if (preset.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                horizontalPadding = 12.dp,
            )
            SmButton("Rename", { onRename(preset) }, icon = Icons.Rounded.Edit, horizontalPadding = 12.dp)
            SmButton("Duplicate", { onDuplicate(preset) }, horizontalPadding = 12.dp)
        }
        SmButton("Share", { onShare(preset) }, icon = Icons.Rounded.Share, horizontalPadding = 12.dp)
        SmButton("Copy APO", { onCopy(preset) }, icon = Icons.Rounded.ContentCopy, horizontalPadding = 12.dp)
        Box {
            SmButton("Export…", { exportMenu = true }, icon = Icons.Rounded.Save, horizontalPadding = 12.dp)
            DropdownMenu(
                containerColor = t.s3,
                border = BorderStroke(1.dp, t.line2),
                expanded = exportMenu, onDismissRequest = { exportMenu = false },
            ) {
                EQ_FORMATS.forEach { (key, label) ->
                    DropdownMenuItem(text = { SmText(label) }, onClick = { exportMenu = false; onExport(preset, key) })
                }
            }
        }
        if (inLibrary) {
            SmButton("Delete", { onDelete(preset) }, icon = Icons.Rounded.Delete, horizontalPadding = 12.dp)
        }
    }
    HorizontalDivider(color = t.line)
    SmButton("Send to DAC", onSendToDevice, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal, icon = Icons.Rounded.Usb)
    SmText(
        "Loads it in the editor, then writes it to a slot on your DAC after a preview.",
        color = t.tx2, size = d.small, maxLines = 3,
    )
}
