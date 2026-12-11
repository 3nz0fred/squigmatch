package app.squigmatch.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.squigmatch.android.EngineState
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.UiState
import app.squigmatch.android.device.catalogueLine
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.update.UpdateCheck
import app.squigmatch.android.update.Updater

private val ThemeOptions = listOf("system" to "System", "light" to "Light", "dark" to "Dark", "black" to "Black")
private val FallbackPresets = listOf(5, 8, 10, 15, 20, 30, 50, 100)
private const val ABOUT_ITEM = 4   // index of the "About & updates" card in the list

/** The Settings screen: appearance, defaults for the app's start, saved profiles, and about and updates. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    state: UiState,
    settings: AppSettings,
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    jumpToAbout: Boolean,
    onAboutShown: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val engine = state.engine
    val listState = rememberLazyListState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var saving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Profile?>(null) }
    var deleting by remember { mutableStateOf<Profile?>(null) }

    LaunchedEffect(jumpToAbout) {
        if (jumpToAbout) {
            listState.animateScrollToItem(ABOUT_ITEM)
            onAboutShown()
        }
    }

    // Back from the "install unknown apps" page: carry on with an update that was waiting for it.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.resumeUpdate()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = glassContainer(MaterialTheme.colorScheme.background),
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            GlassBar {
                LargeFlexibleTopAppBar(
                    colors = glassBarColors(),
                    title = { Text("Settings") },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    scrollBehavior = scroll,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "appearance") { AppearanceCard(settings, vm) }
            item(key = "defaults") { DefaultsCard(settings, engine, vm) }
            item(key = "profiles") {
                ProfilesCard(
                    profiles = settings.profiles,
                    canSave = engine != null,
                    onLoad = vm::loadProfile,
                    onSave = { saving = true },
                    onRename = { renaming = it },
                    onDelete = { deleting = it },
                )
            }
            // Rig converter (compare/RigConverter.kt): load or remove the 711 <-> 5128 conversion
            item(key = "converter") { app.squigmatch.android.compare.ConverterSettingsCard(onChanged = vm::refreshState) }
            item(key = "about") { AboutCard(settings, state, vm) }
        }
    }

    if (saving) {
        NameDialog(
            title = "Save profile", initial = "", confirm = "Save",
            onConfirm = { vm.saveProfile(it); saving = false },
            onDismiss = { saving = false },
        )
    }
    renaming?.let { profile ->
        NameDialog(
            title = "Rename profile", initial = profile.name, confirm = "Rename",
            onConfirm = { vm.renameProfile(profile.id, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { profile ->
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${profile.name}\"?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteProfile(profile.id); deleting = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    if (state.needsInstallPermission) {
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = vm::cancelInstallPermission,
            title = { Text("Allow installs") },
            text = {
                Text(
                    "Android only lets SquigMatch install an update once you allow it. On the next page, turn on " +
                        "\"Allow from this source\". Then come back here and the update carries on.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.confirmInstallPermission()
                    context.startActivity(Updater.unknownSourcesIntent(context))
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = vm::cancelInstallPermission) { Text("Not now") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppearanceCard(settings: AppSettings, vm: MainViewModel) {
    val themes by vm.themes.state.collectAsState()
    var editing by remember { mutableStateOf(false) }
    val wallpaperOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    SectionCard(title = "Appearance", container = MaterialTheme.colorScheme.surfaceContainer) {
        val glassOk = styleChoiceEnabled(vm.glassValues)
        Text("Style", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("current" to "Current", "glass" to "Glass").forEach { (key, label) ->
                ToggleButton(
                    checked = settings.style == key, onCheckedChange = { vm.setStyle(key) },
                    enabled = key != "glass" || glassOk,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label) }
            }
        }
        if (!glassOk) {
            Text(
                "Glass isn't available: the style values couldn't be read.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("Theme", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ThemeOptions.forEach { (key, label) ->
                ToggleButton(
                    checked = settings.theme == key, onCheckedChange = { vm.setTheme(key) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label) }
            }
        }
        SettingsSwitch(
            "Wallpaper colours",
            if (wallpaperOk) "Buttons, bars, cards and highlights take colours from your wallpaper. Graph line colours stay as set in Graph colours."
            else "Needs Android 12 or newer. This phone runs Android ${Build.VERSION.RELEASE}, which has no wallpaper colours.",
            settings.dynamicColour && wallpaperOk, vm::setDynamicColour, enabled = wallpaperOk,
        )
        SchemeSwatches()
        Text("Colour theme", style = MaterialTheme.typography.titleMedium)
        Text(
            if (settings.dynamicColour && wallpaperOk) "Wallpaper colours are on. Choosing a colour theme turns them off."
            else "Presets and your own themes. Saved themes appear here.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (themes.presets + themes.custom).forEach { t ->
                val id = t.id ?: (app.squigmatch.android.ui.theme.CUSTOM_PREFIX + t.name)
                FilterChip(
                    selected = settings.themeId == id && !(settings.dynamicColour && wallpaperOk),
                    onClick = { vm.setThemeId(id) }, label = { Text(t.name) },
                )
            }
        }
        FilledTonalButton(onClick = { editing = true }) { Text("Edit and save themes…") }
        themes.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    if (editing) {
        app.squigmatch.android.ui.theme.ThemeEditorDialog(
            state = themes, controller = vm.themes, currentId = settings.themeId,
            onUse = { vm.setThemeId(it) }, onDismiss = { editing = false; vm.themes.dismissMessage() },
        )
    }
}

/** The colours the app is drawn with right now: primary, secondary, tertiary and surface. */
@Composable
private fun SchemeSwatches() {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("Primary" to scheme.primary, "Secondary" to scheme.secondary, "Tertiary" to scheme.tertiary, "Surface" to scheme.surfaceContainerHighest)
            .forEach { (name, colour) ->
                androidx.compose.foundation.layout.Box(
                    Modifier.size(width = 56.dp, height = 32.dp)
                        .background(colour, MaterialTheme.shapes.small)
                        .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.small)
                        .semantics { contentDescription = "$name colour" },
                )
            }
        Text("Current colours", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DefaultsCard(settings: AppSettings, engine: EngineState?, vm: MainViewModel) {
    val d = settings.defaults
    val current = engine?.settings
    val bands = d.bands ?: current?.nBands ?: 10
    val device = d.device ?: current?.device.orEmpty()
    val tab = d.tab ?: "iem"
    SectionCard(title = "Defaults", container = MaterialTheme.colorScheme.surfaceContainer) {
        Text("Open tab", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("iem" to "IEMs", "headphone" to "Headphones").forEach { (key, label) ->
                ToggleButton(
                    checked = tab == key, onCheckedChange = { vm.setDefaultTab(key) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label) }
            }
        }
        Text("Bands", style = MaterialTheme.typography.titleMedium)
        NumberField(
            "Bands", bands.toDouble(), FitRanges.MIN_BANDS.toDouble()..FitRanges.MAX_BANDS.toDouble(),
            onCommit = { vm.setDefaultBands(it.toInt()) }, modifier = Modifier.width(120.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (engine?.presets ?: FallbackPresets).forEach { n ->
                ToggleButton(
                    checked = bands == n, onCheckedChange = { vm.setDefaultBands(n) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("$n") }
            }
        }
        DropdownField(
            label = "Device",
            value = device,
            options = engine?.devices.orEmpty(),
            optionLabel = { it },
            onSelect = vm::setDefaultDevice,
            modifier = Modifier.fillMaxWidth(),
            enabled = engine != null,
        )
        SettingsSwitch(
            "Max out", "Follow the target as closely as the device allows: full range, most gain and Q.",
            d.maxOut ?: current?.maxOut ?: false, vm::setDefaultMaxOut,
        )
        SettingsSwitch(
            "Shelf filters", "Use low and high shelves where they help.",
            d.shelves ?: current?.useShelves ?: true, vm::setDefaultShelves,
        )
        SettingsSwitch(
            "Smooth first", "Fit a smoothed difference: 1/24 octave, widening to 1/3 octave above 5 kHz.",
            d.smooth ?: current?.smoothing ?: true, vm::setDefaultSmooth,
        )
        SettingsSwitch(
            "Add preferences as filters", "Keep the preferences as their own filters instead of blending them into the fit.",
            d.layer ?: current?.layerPrefs ?: true, vm::setDefaultLayer,
        )
        Text(
            "Used when the app starts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProfilesCard(
    profiles: List<Profile>,
    canSave: Boolean,
    onLoad: (Profile) -> Unit,
    onSave: () -> Unit,
    onRename: (Profile) -> Unit,
    onDelete: (Profile) -> Unit,
) {
    SectionCard(
        title = "Profiles", subtitle = "Saved fit settings, limits and target preferences.",
        container = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        if (profiles.isEmpty()) {
            Text("No profiles yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        profiles.forEach { p ->
            ListItem(
                headlineContent = { Text(p.name) },
                supportingContent = { Text(profileSummary(p)) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onLoad(p) }, enabled = canSave) { Text("Load") }
                TextButton(onClick = { onRename(p) }) { Text("Rename") }
                TextButton(onClick = { onDelete(p) }) { Text("Delete") }
            }
            HorizontalDivider()
        }
        FilledTonalButton(
            onClick = onSave, enabled = canSave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, Modifier.size(18.dp))
            Text("Save current…", Modifier.padding(start = 8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AboutCard(settings: AppSettings, state: UiState, vm: MainViewModel) {
    val context = LocalContext.current
    val installed = remember { Updater.installedVersion(context) }
    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            vm.say("No app here can open $url.")
        }
    }

    SectionCard(title = "About & updates", container = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            headlineContent = { Text("Version") },
            supportingContent = { Text(installed) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        ListItem(
            headlineContent = { Text("Licence") },
            supportingContent = { Text("MIT") },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        ListItem(
            headlineContent = { Text("GitHub") },
            supportingContent = { Text(Updater.REPO_PAGE.removePrefix("https://")) },
            modifier = Modifier.clickable { openUrl(Updater.REPO_PAGE) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        HorizontalDivider()

        val catalogue by vm.catalogue.collectAsState()
        LaunchedEffect(Unit) { vm.loadCatalogue() }
        Text("Supported devices", style = MaterialTheme.typography.titleMedium)
        Text(
            catalogue.status?.let(::catalogueLine) ?: "Built-in device list",
            style = MaterialTheme.typography.bodyMedium,
        )
        catalogue.status?.error?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        FilledTonalButton(
            onClick = { vm.checkCatalogue() }, enabled = !catalogue.checking,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Check for new devices") }
        if (catalogue.checking) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        HorizontalDivider()

        Text("Update channel", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("stable" to "Stable", "beta" to "Beta").forEach { (key, label) ->
                ToggleButton(
                    checked = settings.updateChannel == key, onCheckedChange = { vm.setUpdateChannel(key) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label) }
            }
        }
        SettingsSwitch(
            "Check for updates on start", "Look once each time the app starts and offer to update.",
            settings.checkUpdatesOnStart, vm::setCheckUpdatesOnStart,
        )

        val check = state.updateCheck
        FilledTonalButton(
            onClick = { vm.checkForUpdates() },
            enabled = check !is UpdateCheck.Checking && !state.downloading,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Check now") }

        when (check) {
            UpdateCheck.Idle -> Unit
            UpdateCheck.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LoadingIndicator(Modifier.size(28.dp))
                Text("Checking…", style = MaterialTheme.typography.bodyMedium)
            }
            is UpdateCheck.Current -> Text(
                "You have the latest version (${check.installed}).",
                style = MaterialTheme.typography.bodyMedium,
            )
            is UpdateCheck.Failed -> Text(
                check.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            )
            is UpdateCheck.Available -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "SquigMatch ${check.release.version} is available. You have $installed.",
                    style = MaterialTheme.typography.titleSmall,
                )
                TextButton(onClick = { openUrl(check.release.pageUrl) }) { Text("What's new") }
                if (state.downloading) {
                    val p = state.downloadProgress
                    if (p != null) {
                        LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                Button(
                    onClick = vm::installUpdate, enabled = !state.downloading,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(if (state.downloading) "Downloading…" else "Update now") }
            }
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        containerColor = glassTint(AlertDialogDefaults.containerColor),
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                singleLine = true,
                label = { Text("Name") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SettingsSwitch(title: String, support: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(support) },
        trailingContent = { StyledSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
