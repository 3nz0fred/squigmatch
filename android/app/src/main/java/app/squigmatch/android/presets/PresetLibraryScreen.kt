package app.squigmatch.android.presets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val AUTOEQ_URL = "https://github.com/jaakkopasanen/AutoEq"
private const val OPRA_URL = "https://github.com/opra-project/OPRA"

/**
 * The preset library: My Library, Favourites and Discover online (AutoEQ and OPRA), with search, a detail sheet
 * per preset, and import and export of library files. Messages flow through the root snackbar in App.kt.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetLibraryScreen(
    vm: PresetsViewModel,
    onOpenInEditor: (PresetDto, savedCopy: Boolean) -> Unit,
    onSendToDevice: (PresetDto, savedCopy: Boolean) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingExport by remember { mutableStateOf<ExportedFile?>(null) }
    var renaming by remember { mutableStateOf<PresetDto?>(null) }
    var deleting by remember { mutableStateOf<PresetDto?>(null) }
    var exportMenu by remember { mutableStateOf(false) }
    val online = ui.tab == PresetTab.Online

    // Pick up presets saved from Match or Editor whenever the Presets tab opens.
    LaunchedEffect(Unit) { vm.refresh() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { readPresetFile(context, uri) }.getOrNull() }
            if (file == null) vm.say("Could not read that file.") else vm.importFile(file.first, file.second)
        }
    }

    fun saveTo(uri: Uri?, file: ExportedFile?) {
        if (uri == null || file == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.text.toByteArray()) }
                }.isSuccess
            }
            vm.say(if (ok) "Saved ${file.name}." else "Could not save ${file.name}.")
        }
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val file = pendingExport
        pendingExport = null
        saveTo(uri, file)
    }
    val textSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = pendingExport
        pendingExport = null
        saveTo(uri, file)
    }

    fun sendText(file: ExportedFile) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            putExtra(Intent.EXTRA_TEXT, file.text)
        }
        context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = t.tx,
        modifier = Modifier.fillMaxSize(),
        topBar = {
            SmPhoneBar(
                title = "Presets",
                modifier = Modifier.statusBarsPadding(),
                chip = { SmChip("${ui.library.size} saved") },
                actions = {
                    SmButton(
                        null, { importer.launch(arrayOf("text/*", "application/json", "application/octet-stream")) },
                        icon = Icons.Rounded.Download, contentDescription = "Import presets",
                    )
                    Box {
                        SmButton(
                            null, { exportMenu = true },
                            icon = Icons.Rounded.Upload, contentDescription = "Export presets",
                        )
                        DropdownMenu(
                            containerColor = t.s3,
                            border = BorderStroke(1.dp, t.line2),
                            expanded = exportMenu, onDismissRequest = { exportMenu = false },
                        ) {
                            listOf("all" to "Whole library", "favourites" to "Favourites only").forEach { (which, label) ->
                                DropdownMenuItem(
                                    text = { SmText(label) },
                                    onClick = {
                                        exportMenu = false
                                        scope.launch { vm.exportLibrary(which)?.let { pendingExport = it; saver.launch(it.name) } }
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp, top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "tabs") {
                val tabs = PresetTab.entries
                SmSegmented(
                    options = tabs.map { if (it == PresetTab.Online) "Discover" else if (it == PresetTab.Library) "Library" else it.label },
                    selected = ui.tab.ordinal,
                    onSelect = { vm.setTab(tabs[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item(key = "search") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmSearchField(
                        value = ui.query,
                        onValueChange = vm::setQuery,
                        modifier = Modifier.weight(1f),
                        hint = if (online) "Search AutoEQ and OPRA" else "Search my presets",
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = t.tx2) },
                        showClear = true,
                        onEnter = if (online) ({ if (ui.query.isNotBlank() && !ui.loading) vm.search() }) else null,
                        onEscape = { vm.setQuery("") },
                    )
                    if (online) {
                        SmButton(
                            "Search",
                            vm::search,
                            kind = SmButtonKind.Primary,
                            enabled = !ui.loading && ui.query.isNotBlank(),
                        )
                    }
                }
            }

            item(key = "chips") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (online) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            SOURCE_CHIPS.forEach { (key, label) ->
                                SmChip(label, selected = ui.source == key, onClick = { vm.setSource(key) })
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        KIND_CHIPS.forEach { (key, label) ->
                            SmChip(label, selected = ui.kind == key, onClick = { vm.setKind(key) })
                        }
                    }
                }
            }

            if (ui.loading) {
                item(key = "loading") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)),
                            color = t.acText,
                            trackColor = t.track,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                            SmText(ui.progress.ifBlank { "Searching…" }, modifier = Modifier.weight(1f), size = d.small)
                        }
                    }
                }
            }

            if (online) {
                if (!ui.loading && ui.results.isEmpty()) {
                    item(key = "empty") {
                        EmptyNote(
                            ui.searchedQuery?.let { "Nothing matches “$it”. Try a shorter name." }
                                ?: "Search AutoEQ and OPRA for your headphones or IEMs.",
                        )
                    }
                }
                items(ui.results, key = { it.raw }) { result ->
                    ResultRow(result, onClick = { vm.openOnline(result) })
                }
            } else {
                if (!ui.loading && ui.items.isEmpty()) {
                    item(key = "empty") {
                        EmptyNote(
                            when {
                                ui.query.isNotBlank() -> "No presets match “${ui.query.trim()}”."
                                ui.kind != null -> "No ${KIND_CHIPS.first { it.first == ui.kind }.second} presets here. Choose All to see every preset."
                                ui.tab == PresetTab.Favourites -> "No favourites yet. Tap the star on a preset to keep it here."
                                else -> "My Library is empty. Save an EQ from the editor, import a file, or find presets online."
                            },
                        )
                    }
                }
                items(ui.items, key = { it.key }) { preset ->
                    PresetRow(preset, onClick = { vm.openDetail(preset) }, onFavourite = { vm.favourite(preset, it) })
                }
            }

            item(key = "credits") { CreditsNote() }
        }
    }

    ui.detail?.let { detail ->
        PresetDetailSheet(
            detail = detail,
            onDismiss = vm::closeDetail,
            onOpenInEditor = { vm.openInEditor(onOpenInEditor) },
            onSendToDevice = { vm.openInEditor(onSendToDevice) },
            onSaveToLibrary = vm::saveOnline,
            onFavourite = vm::favourite,
            onRename = { renaming = it },
            onDuplicate = vm::duplicate,
            onDelete = { deleting = it },
            onShare = { preset -> scope.launch { vm.exportPreset(preset, "apo")?.let(::sendText) } },
            onExport = { preset, format ->
                scope.launch { vm.exportPreset(preset, format)?.let { pendingExport = it; textSaver.launch(it.name) } }
            },
            onCopy = { preset ->
                scope.launch {
                    vm.exportPreset(preset, "apo")?.let { file ->
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(file.name, file.text))
                        vm.say("Copied ${file.name} as APO to the clipboard.")
                    }
                }
            },
        )
    }

    ui.importReport?.let { ImportReportDialog(it, onDismiss = vm::dismissImportReport) }

    renaming?.let { preset ->
        RenamePresetDialog(
            current = preset.name,
            onDismiss = { renaming = null },
            onConfirm = { name -> vm.rename(preset, name); renaming = null },
        )
    }
    deleting?.let { preset ->
        ConfirmDeletePresetDialog(
            name = preset.name,
            onDismiss = { deleting = null },
            onConfirm = { vm.delete(preset); deleting = null },
        )
    }
}

/** A library row: name, author and details, the source badge and the favourite star. */
@Composable
private fun PresetRow(preset: PresetDto, onClick: () -> Unit, onFavourite: (Boolean) -> Unit) {
    val t = LocalSmTokens.current
    PresetCard(
        name = preset.name,
        supporting = joinDetails(preset.author, preset.details),
        source = preset.source,
        onClick = onClick,
        trailing = {
            IconToggleButton(checked = preset.favourite, onCheckedChange = onFavourite) {
                Icon(
                    if (preset.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = if (preset.favourite) "Remove from favourites" else "Add to favourites",
                    tint = if (preset.favourite) t.warn else t.tx2,
                )
            }
        },
    )
}

/** A Discover result: name, author and details, and the source badge. */
@Composable
private fun ResultRow(result: OnlineResultDto, onClick: () -> Unit) {
    PresetCard(
        name = result.name,
        supporting = joinDetails(result.author, result.details),
        source = result.source,
        onClick = onClick,
    )
}

@Composable
private fun PresetCard(
    name: String,
    supporting: String,
    source: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    SmPane(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        contentPadding = 12.dp,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SmText(name, weight = FontWeight.SemiBold, maxLines = 2)
                if (supporting.isNotEmpty()) {
                    SmText(supporting, color = t.tx2, size = d.small, maxLines = 2)
                }
            }
            SourceBadge(source)
            trailing?.invoke()
        }
    }
}

@Composable
private fun SourceBadge(source: String) {
    val t = LocalSmTokens.current
    val mine = source == "mine"
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.background(if (mine) t.acs else t.s2, shape)
            .border(1.dp, if (mine) t.acText.copy(alpha = 0.25f) else t.line, shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        SmText(sourceLabel(source), color = if (mine) t.onAcs else t.tx2, size = 11.5.sp, weight = FontWeight.Medium)
    }
}

@Composable
private fun EmptyNote(text: String) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 20.dp) {
        SmText(text, color = t.tx2, maxLines = 4)
    }
}

/** The credit line for the two online sources, with links to each project. */
@Composable
private fun CreditsNote() {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val linkStyle = TextLinkStyles(SpanStyle(color = t.acText, textDecoration = TextDecoration.Underline))
    val text = buildAnnotatedString {
        append("Online presets from ")
        withLink(LinkAnnotation.Url(AUTOEQ_URL, linkStyle)) { append("AutoEQ") }
        append(" (MIT) and ")
        withLink(LinkAnnotation.Url(OPRA_URL, linkStyle)) { append("OPRA") }
        append(" (CC BY-SA 4.0)")
    }
    Text(
        text,
        color = t.tx2,
        fontSize = d.small,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

/** "author · details", skipping whichever is blank. */
private fun joinDetails(author: String, details: String): String =
    listOf(author, details).filter { it.isNotBlank() }.joinToString(" · ")

/** The display name and the text of a file the user picked. */
private fun readPresetFile(context: Context, uri: Uri): Pair<String, String> {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        ?: uri.lastPathSegment.orEmpty()
    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
    return name to text
}
