package app.squigmatch.shared.presets.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmFonts
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.presets.PRESET_FORMATS
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.rounded.Save
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.signedDb
import app.squigmatch.shared.device.ui.DeviceBandTables
import app.squigmatch.shared.device.ui.DeviceCurveLine
import app.squigmatch.shared.device.ui.SharedDeviceChart
import app.squigmatch.shared.eq.SharedBiquad
import app.squigmatch.shared.eq.SharedEqBand
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.presets.SharedPresetTab
import app.squigmatch.shared.presets.SharedPresetsViewModel
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch
import kotlin.math.pow

/** A preset's kind as the user reads it. */
private fun kindLabel(kind: String): String = when (kind) {
    "iem" -> "IEM"
    "headphone" -> "Headphone"
    else -> kind.replaceFirstChar { it.uppercase() }
}

private val KINDS: List<Pair<String?, String>> = listOf(null to "All", "iem" to "IEMs", "headphone" to "Headphones")

private const val AUTOEQ_URL = "https://github.com/jaakkopasanen/AutoEq"
private const val OPRA_URL = "https://github.com/opra-project/OPRA"

/** A button that opens a short menu of [choices] (value to label). */
@Composable
private fun MenuButton(text: String, icon: ImageVector, choices: List<Pair<String, String>>, onChoose: (String) -> Unit) {
    val t = LocalSmTokens.current
    var open by remember { mutableStateOf(false) }
    Box {
        SmButton(text, { open = true }, icon = icon)
        DropdownMenu(open, { open = false }, containerColor = t.s3, border = BorderStroke(1.dp, t.line2)) {
            choices.forEach { (value, label) ->
                DropdownMenuItem(text = { SmText(label) }, onClick = { open = false; onChoose(value) })
            }
        }
    }
}

/** Who the online presets come from, with a link to each project. */
@Composable
private fun Credits() {
    val t = LocalSmTokens.current
    val urls = LocalPlatformServices.current.urls
    val style = TextLinkStyles(SpanStyle(color = t.acText, textDecoration = TextDecoration.Underline))
    val text = buildAnnotatedString {
        fun link(label: String, url: String) = withLink(LinkAnnotation.Clickable(url, style) { urls.open(url) }) { append(label) }
        append("Online presets from ")
        link("AutoEQ", AUTOEQ_URL)
        append(" (MIT) and ")
        link("OPRA", OPRA_URL)
        append(" (CC BY-SA 4.0)")
    }
    Text(text, color = t.tx2, fontSize = 11.5.sp, lineHeight = 16.sp, letterSpacing = 0.sp, fontFamily = LocalSmFonts.current.pick(false, FontWeight.Normal))
}

@Composable
private fun previewCurve(eq: EqDocument): Pair<List<Double>, List<Double>> {
    val grid = remember { SharedBiquad.logGrid(96) }
    val freqs = remember(grid) { grid.map { it.toDouble() } }
    val db = remember(eq, grid) {
        val bands = eq.bands.map { SharedEqBand(it.type, it.fc, it.gain, it.q, it.enabled) }
        SharedBiquad.curveDb(bands, grid).map { it.toDouble() }
    }
    return freqs to db
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SharedPresetsScreen(
    vm: SharedPresetsViewModel,
    onOpenInEditor: (EqDocument, String) -> Unit = { _, _ -> },
    onSendToDevice: (EqDocument, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val ui by vm.ui.collectAsState()
    val t = LocalSmTokens.current
    val services = LocalPlatformServices.current
    val scope = rememberCoroutineScope()

    val showOnline = ui.tab == SharedPresetTab.Online

    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp

        val listPane: @Composable (Modifier) -> Unit = { mod ->
            SmPane(mod, contentPadding = 12.dp, spacing = 10.dp) {
                SmStepHeader(
                    title = "Presets",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmButton("Import", { vm.importFrom(services.files) }, icon = Icons.Rounded.FileOpen, contentDescription = "Import presets")
                            // a narrow screen has no room for the second word beside the title
                            MenuButton(if (wide) "Export library" else "Export", Icons.Rounded.Save, listOf("all" to "Whole library", "favourites" to "Favourites only")) {
                                vm.exportLibraryTo(services.files, it)
                            }
                        }
                    },
                )
                SmSegmented(
                    options = SharedPresetTab.entries.map { if (!wide && it == SharedPresetTab.Online) "Discover" else it.label },
                    selected = ui.tab.ordinal,
                    onSelect = { vm.setTab(SharedPresetTab.entries[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmSearchField(
                        value = ui.query,
                        onValueChange = vm::setQuery,
                        hint = if (showOnline) "Search AutoEQ / OPRA…" else "Filter library…",
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = t.tx2) },
                        showClear = true,
                        onEnter = if (showOnline) ({ if (ui.query.isNotBlank() && !ui.loading) vm.searchOnline() }) else null,
                        onEscape = { vm.setQuery("") },
                        modifier = Modifier.weight(1f),
                    )
                    if (showOnline) {
                        SmButton("Search", vm::searchOnline, kind = SmButtonKind.Primary, icon = Icons.Rounded.Search, enabled = ui.query.isNotBlank() && !ui.loading)
                    }
                }
                if (showOnline) {
                    val srcList = listOf("all", "autoeq", "opra")
                    SmSegmented(
                        options = listOf("All", "AutoEQ", "OPRA"),
                        selected = srcList.indexOf(ui.source).coerceAtLeast(0),
                        onSelect = { vm.setSource(srcList[it]) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KINDS.forEach { (key, label) ->
                        SmChip(label, selected = ui.kind == key, onClick = { vm.setKind(key) })
                    }
                }
                // what a search or download is doing, over the results it will change
                if (showOnline && ui.loading && ui.results.isNotEmpty() && ui.progress.isNotBlank()) {
                    SmText(ui.progress, color = t.tx2, size = 12.sp, maxLines = 2)
                }
                Column(Modifier.then(if (wide) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (showOnline) {
                        if (ui.results.isEmpty()) {
                            SmText(
                                if (ui.loading) ui.progress.ifBlank { "Searching…" }
                                else if (ui.searchedQuery != null) "No online results for \u201c${ui.searchedQuery}\u201d."
                                else "Search AutoEQ and OPRA presets.",
                                color = t.tx2, size = 12.sp,
                            )
                        } else {
                            ui.results.forEach { res ->
                                val isSel = ui.selectedOnline?.raw == res.raw
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                        .background(if (isSel) t.s3 else t.s2)
                                        .border(1.dp, if (isSel) t.acText else Color.Transparent, RoundedCornerShape(9.dp))
                                        .clickable { vm.selectOnline(res) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        SmText(res.name, size = 12.5.sp, weight = FontWeight.SemiBold, maxLines = 1)
                                        SmText(listOf(res.source, res.author, res.details).filter { it.isNotBlank() }.joinToString(" \u00b7 "), color = t.tx2, size = 11.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    } else {
                        if (ui.items.isEmpty()) {
                            SmText(
                                if (ui.kind != null && ui.query.isBlank()) "No ${KINDS.first { it.first == ui.kind }.second} presets here. Choose All to see every preset."
                                else if (ui.tab == SharedPresetTab.Favourites) "No favourite presets yet."
                                else "No saved presets yet. Fit an EQ and click Save preset.",
                                color = t.tx2, size = 12.sp,
                            )
                        } else {
                            ui.items.forEach { p ->
                                val isSel = ui.selectedPreset?.key == p.key && ui.previewInLibrary
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                        .background(if (isSel) t.s3 else t.s2)
                                        .border(1.dp, if (isSel) t.acText else Color.Transparent, RoundedCornerShape(9.dp))
                                        .clickable { vm.selectLocal(p) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        SmText(p.name, size = 12.5.sp, weight = FontWeight.SemiBold, maxLines = 1)
                                        SmText("${p.eq.bands.size} bands \u00b7 preamp ${signedDb(p.eq.preamp)} dB" + if (p.kind.isNotBlank()) " \u00b7 ${kindLabel(p.kind)}" else "", color = t.tx2, size = 11.sp, maxLines = 1)
                                    }
                                    Icon(
                                        if (p.favourite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                        contentDescription = "Favourite",
                                        tint = if (p.favourite) Color(0xFFF59E0B) else t.tx2.copy(alpha = 0.6f),
                                        modifier = Modifier.size(18.dp).clickable { vm.toggleFavourite(p) },
                                    )
                                }
                            }
                        }
                    }
                }
                Credits()
                // no status bar below the panes here
                if (!wide) (ui.error ?: ui.message)?.let { SmText(it, color = if (ui.error != null) t.bad else t.tx2, size = 12.sp, maxLines = 3) }
            }
        }

        val detailPane: @Composable (Modifier) -> Unit = { mod ->
            SmPane(mod, contentPadding = 14.dp, spacing = 10.dp) {
                val p = ui.selectedPreset
                if (p == null) {
                    Box(Modifier.fillMaxWidth().weight(1f, fill = wide), contentAlignment = Alignment.Center) {
                        SmText(if (ui.loading) "Loading preview…" else "Select a preset to inspect its curve and filters.", color = t.tx2, size = 13.sp)
                    }
                } else {
                    val (freqs, db) = previewCurve(p.eq)
                    val headerIcons: @Composable () -> Unit = {
                        if (!ui.previewInLibrary && ui.selectedOnline != null) {
                            SmButton("Save to library", { vm.saveOnlineToLibrary(ui.selectedOnline!!) }, kind = SmButtonKind.Primary, icon = Icons.Rounded.BookmarkAdd)
                        } else if (ui.previewInLibrary) {
                            SmButton(null, { vm.toggleFavourite(p) }, icon = if (p.favourite) Icons.Rounded.Star else Icons.Rounded.StarOutline, tooltip = "Favourite")
                            SmButton(null, vm::openRename, icon = Icons.Rounded.Edit, tooltip = "Rename")
                            SmButton(null, { vm.duplicate(p) }, icon = Icons.Rounded.ContentCopy, tooltip = "Duplicate")
                            SmButton(null, vm::openDelete, icon = Icons.Rounded.Delete, tooltip = "Delete")
                        }
                    }
                    val subtitleText = listOf(
                        "${p.eq.bands.size} bands",
                        "preamp ${signedDb(p.eq.preamp)} dB",
                        p.author.takeIf { it.isNotBlank() },
                        p.kind.takeIf { it.isNotBlank() }?.let(::kindLabel),
                    ).filterNotNull().joinToString(" \u00b7 ")
                    if (wide) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                SmText(p.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                                SmText(subtitleText, color = t.tx2, size = 12.sp)
                            }
                            headerIcons()
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmText(p.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 2)
                            SmText(subtitleText, color = t.tx2, size = 12.sp, maxLines = 2)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { headerIcons() }
                        }
                    }

                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmButton("Open in EQ editor", { onOpenInEditor(p.eq, p.name) }, kind = SmButtonKind.Primary, icon = Icons.Rounded.Tune)
                        SmButton("Send to device", { onSendToDevice(p.eq, p.name) }, icon = Icons.AutoMirrored.Rounded.Send)
                        SmButton(
                            "Copy APO",
                            {
                                scope.launch {
                                    vm.exportPreset(p, "apo")?.let { f ->
                                        services.clipboard.copyText(f.name, f.text)
                                    }
                                }
                            },
                            icon = Icons.Rounded.ContentCopy,
                        )
                        MenuButton("Export\u2026", Icons.Rounded.Save, PRESET_FORMATS) { vm.exportPresetTo(services.files, p, it) }
                    }

                    SharedDeviceChart(
                        freqs = freqs,
                        lines = listOf(DeviceCurveLine(db, t.acText, width = 2.5.dp, label = p.name)),
                        height = if (wide) 240.dp else 180.dp,
                    )

                    Column(Modifier.then(if (wide) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier)) {
                        DeviceBandTables(p.eq.bands, twoColumns = wide)
                    }
                }
            }
        }

        if (wide) {
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listPane(Modifier.width(360.dp).fillMaxHeight())
                    detailPane(Modifier.weight(1f).fillMaxHeight())
                }
                val status = ui.error ?: ui.message ?: "${ui.library.size} presets in library"
                SmPane(Modifier.fillMaxWidth().height(44.dp), contentPadding = 10.dp) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        SmText(status, color = if (ui.error != null) t.bad else t.tx2, size = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listPane(Modifier.fillMaxWidth())
                detailPane(Modifier.fillMaxWidth())
            }
        }
    }

    ui.importReport?.let { report ->
        Dialog(onDismissRequest = vm::dismissImportReport) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = 440.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                    SmText(report.headline, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 3)
                    SmText("Left out:", color = t.tx2, size = 12.sp)
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        report.warnings.forEach { SmText(it, size = 12.sp, maxLines = 4) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmButton("Close", vm::dismissImportReport, kind = SmButtonKind.Primary)
                    }
                }
            }
        }
    }

    if (ui.renameOpen && ui.selectedPreset != null) {
        var text by remember(ui.selectedPreset?.name) { mutableStateOf(ui.selectedPreset?.name.orEmpty()) }
        Dialog(onDismissRequest = vm::dismissRename) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                    SmText("Rename preset", size = 16.sp, weight = FontWeight.SemiBold)
                    SmField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Preset name",
                        onEnter = { vm.renameSelected(text) },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmButton("Cancel", vm::dismissRename)
                        Spacer(Modifier.width(8.dp))
                        SmButton("Save", { vm.renameSelected(text) }, kind = SmButtonKind.Primary)
                    }
                }
            }
        }
    }

    if (ui.deleteConfirmOpen && ui.selectedPreset != null) {
        val name = ui.selectedPreset!!.name
        Dialog(onDismissRequest = vm::dismissDelete) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                    SmText("Delete \u201c$name\u201d?", size = 16.sp, weight = FontWeight.SemiBold)
                    SmText("This removes the preset from your library.", color = t.tx2, size = 12.5.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmButton("Cancel", vm::dismissDelete)
                        Spacer(Modifier.width(8.dp))
                        SmButton("Delete", vm::deleteSelected, kind = SmButtonKind.Primary)
                    }
                }
            }
        }
    }
}
