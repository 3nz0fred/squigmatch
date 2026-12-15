package app.squigmatch.android.presets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.PresetDto
import app.squigmatch.android.eq.BandBadge
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import app.squigmatch.android.ui.theme.glassTint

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
    val preset = detail.preset
    val online = detail.online
    // Opens straight to full height. The set lists the states the sheet may take (Hidden and Expanded), so
    // PartiallyExpanded is never used; Expanded must be in it or the sheet throws when it opens.
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(preset?.name ?: online?.name.orEmpty(), style = MaterialTheme.typography.headlineSmall)
            val byline = listOf(preset?.author ?: online?.author.orEmpty(), preset?.details ?: online?.details.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (byline.isNotEmpty()) {
                Text(byline, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            when {
                detail.busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LoadingIndicator(Modifier.size(32.dp))
                    Text("Loading the curve…", style = MaterialTheme.typography.bodyMedium)
                }
                preset == null -> Text(
                    "This preset could not be opened. Check the connection and try again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = glassSafeTextColor(MaterialTheme.colorScheme.error),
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PresetPreview(preset: PresetDto) {
    var showBands by rememberSaveable { mutableStateOf(false) }
    val eq = remember(preset.eq) { presetEqState(preset.eq) }

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf("Curve", "Bands").forEachIndexed { i, label ->
            SegmentedButton(
                selected = showBands == (i == 1),
                onClick = { showBands = i == 1 },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
            ) { Text(label) }
        }
    }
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
    val fits = eqFits(preset.eq)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Preamp", "%+.1f dB".format(preset.eq.preamp), Modifier.weight(1f))
            StatTile("Filters", enabledFilters(preset.eq).toString(), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Fits $MAX_BANDS bands", if (fits) "Yes" else "No", Modifier.weight(1f))
            StatTile("Source", sourceLabel(preset.source), Modifier.weight(1f))
        }
        Text(
            fitsHint(preset.eq.bands.size),
            style = MaterialTheme.typography.bodySmall,
            color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else glassSafeTextColor(MaterialTheme.colorScheme.error),
        )
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier) {
    Surface(modifier = modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** One row per band: number, shape, frequency, gain and Q. Bypassed bands are dimmed and marked. */
@Composable
private fun BandTable(eq: EqState) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HeaderCell("", Modifier.size(32.dp))
            HeaderCell("Shape", Modifier.weight(0.34f))
            HeaderCell("Hz", Modifier.weight(0.22f))
            HeaderCell("dB", Modifier.weight(0.22f))
            HeaderCell("Q", Modifier.weight(0.22f))
        }
        HorizontalDivider()
        eq.bands.forEachIndexed { i, band: EqBand ->
            val tone = if (band.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BandBadge(i, band.enabled, diameter = 26.dp)
                Spacer(Modifier.size(8.dp))
                Text(
                    shapeName(band.type) + if (band.enabled) "" else " · off",
                    style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.34f),
                )
                Text(formatHz(band.fc), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(formatDb(band.gain), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(formatQ(band.q), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/**
 * The actions. Open in editor is the primary one (for a preview it saves a copy first). Save to My Library
 * shows only for a preview. The library actions (Favourite, Rename, Duplicate, Delete) show only for presets
 * in My Library. Share and Copy as APO work for any loaded preset. Write to USER slot waits for device support.
 */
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
    var exportMenu by remember { mutableStateOf(false) }
    SheenButton(onClick = onOpenInEditor, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp))
        Text("Open in editor", Modifier.padding(start = 8.dp))
    }
    if (previewOfOnline) {
        FilledTonalButton(onClick = onSaveToLibrary, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.LibraryAdd, null, Modifier.size(18.dp))
            Text("Save to My Library", Modifier.padding(start = 8.dp))
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (inLibrary) {
            OutlinedButton(onClick = { onFavourite(preset, !preset.favourite) }) {
                Icon(if (preset.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, Modifier.size(18.dp))
                Text(if (preset.favourite) "Unfavourite" else "Favourite", Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = { onRename(preset) }) {
                Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp))
                Text("Rename", Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = { onDuplicate(preset) }) { Text("Duplicate") }
        }
        OutlinedButton(onClick = { onShare(preset) }) {
            Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
            Text("Share", Modifier.padding(start = 6.dp))
        }
        OutlinedButton(onClick = { onCopy(preset) }) {
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
            Text("Copy as APO", Modifier.padding(start = 6.dp))
        }
        Box {
            OutlinedButton(onClick = { exportMenu = true }) {
                Icon(Icons.Rounded.Save, null, Modifier.size(18.dp))
                Text("Export file…", Modifier.padding(start = 6.dp))
            }
            DropdownMenu(
                containerColor = glassTint(MenuDefaults.containerColor),
                expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                EQ_FORMATS.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { exportMenu = false; onExport(preset, key) })
                }
            }
        }
        if (inLibrary) {
            TextButton(
                onClick = { onDelete(preset) },
                colors = ButtonDefaults.textButtonColors(contentColor = glassSafeTextColor(MaterialTheme.colorScheme.error)),
            ) { Text("Delete") }
        }
    }
    HorizontalDivider()
    FilledTonalButton(onClick = onSendToDevice, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Usb, null, Modifier.size(18.dp))
        Text("Send to DAC", Modifier.padding(start = 8.dp))
    }
    Text(
        "Loads it in the editor, then writes it to a slot on your DAC after a preview.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
