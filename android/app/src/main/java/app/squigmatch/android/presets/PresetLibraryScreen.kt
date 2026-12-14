package app.squigmatch.android.presets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.OnlineResultDto
import app.squigmatch.android.PresetDto
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.android.ui.theme.GlassClickSurface
import app.squigmatch.android.ui.theme.GlassStrip
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val AUTOEQ_URL = "https://github.com/jaakkopasanen/AutoEq"
private const val OPRA_URL = "https://github.com/opra-project/OPRA"

/**
 * The preset library: My Library, Favourites and Discover online (AutoEQ and OPRA), with search, a detail sheet
 * per preset, and import and export of library files. [onOpenInEditor] receives the preset to load into the EQ
 * editor (and the app switches to it); [onSendToDevice] gets the same, loads it into the editor and switches to Device.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun PresetLibraryScreen(
    vm: PresetsViewModel,
    onOpenInEditor: (PresetDto, savedCopy: Boolean) -> Unit,
    onSendToDevice: (PresetDto, savedCopy: Boolean) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    var pendingExport by remember { mutableStateOf<ExportedFile?>(null) }
    var renaming by remember { mutableStateOf<PresetDto?>(null) }
    var deleting by remember { mutableStateOf<PresetDto?>(null) }
    var exportMenu by remember { mutableStateOf(false) }
    val online = ui.tab == PresetTab.Online

    LaunchedEffect(ui.message) {
        val message = ui.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        vm.consumeMessage()
    }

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
        containerColor = glassContainer(MaterialTheme.colorScheme.background),
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            GlassBar {
                LargeFlexibleTopAppBar(
                    colors = glassBarColors(),
                    title = { Text("Presets") },
                    subtitle = { Text("${ui.library.size} in My Library") },
                    actions = {
                        IconButton(onClick = { importer.launch(arrayOf("text/*", "application/json", "application/octet-stream")) }) {
                            Icon(Icons.Rounded.Download, contentDescription = "Import presets")
                        }
                        Box {
                            IconButton(onClick = { exportMenu = true }) {
                                Icon(Icons.Rounded.Upload, contentDescription = "Export presets")
                            }
                            DropdownMenu(
                                containerColor = glassTint(MenuDefaults.containerColor),
                                expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                listOf("all" to "Whole library", "favourites" to "Favourites only").forEach { (which, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            exportMenu = false
                                            scope.launch { vm.exportLibrary(which)?.let { pendingExport = it; saver.launch(it.name) } }
                                        },
                                    )
                                }
                            }
                        }
                    },
                    scrollBehavior = scroll,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "tabs") {
                PrimaryScrollableTabRow(selectedTabIndex = ui.tab.ordinal, edgePadding = 0.dp) {
                    PresetTab.entries.forEach { tab ->
                        Tab(selected = ui.tab == tab, onClick = { vm.setTab(tab) }, text = { Text(tab.label) })
                    }
                }
            }

            item(key = "search") {
                GlassStrip {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = ui.query,
                            onValueChange = vm::setQuery,
                            modifier = Modifier.weight(1f).inputTopEdge(hasLabel = false),
                            singleLine = true,
                            shape = MaterialTheme.shapes.large,
                            placeholder = { Text(if (online) "Search AutoEQ and OPRA" else "Search my presets") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = {
                                if (ui.query.isNotEmpty()) {
                                    IconButton(onClick = { vm.setQuery("") }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                imeAction = if (online) ImeAction.Search else ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onSearch = { if (online) vm.search() }),
                        )
                        if (online) {
                            FilledTonalButton(
                                onClick = vm::search,
                                enabled = !ui.loading && ui.query.isNotBlank(),
                                modifier = Modifier.heightIn(min = 56.dp),
                            ) { Text("Search") }
                        }
                    }
                }
            }

            item(key = "chips") {
                GlassStrip {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (online) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SOURCE_CHIPS.forEach { (key, label) ->
                                    FilterChip(selected = ui.source == key, onClick = { vm.setSource(key) }, label = { Text(label) })
                                }
                            }
                        }
                        // The kind chips narrow every tab: My Library and Favourites as well as the Discover results.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            KIND_CHIPS.forEach { (key, label) ->
                                FilterChip(selected = ui.kind == key, onClick = { vm.setKind(key) }, label = { Text(label) })
                            }
                        }
                    }
                }
            }

            if (ui.loading) {
                item(key = "loading") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                LoadingIndicator(Modifier.size(28.dp))
                                Text(
                                    ui.progress.ifBlank { "Searching…" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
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
    GlassClickSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (supporting.isNotEmpty()) {
                    Text(
                        supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SourceBadge(source)
            trailing?.invoke()
        }
    }
}

@Composable
private fun SourceBadge(source: String) {
    val mine = source == "mine"
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (mine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            sourceLabel(source),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun EmptyNote(text: String) {
    GlassStrip(Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        )
    }
}

/** The credit line for the two online sources, with links to each project. */
@Composable
private fun CreditsNote() {
    val primary = MaterialTheme.colorScheme.primary
    val linkStyle = TextLinkStyles(SpanStyle(color = primary, textDecoration = TextDecoration.Underline))
    val text = buildAnnotatedString {
        append("Online presets from ")
        withLink(LinkAnnotation.Url(AUTOEQ_URL, linkStyle)) { append("AutoEQ") }
        append(" (MIT) and ")
        withLink(LinkAnnotation.Url(OPRA_URL, linkStyle)) { append("OPRA") }
        append(" (CC BY-SA 4.0)")
    }
    GlassStrip(Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
    }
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
