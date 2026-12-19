package app.squigmatch.android.ui

import app.squigmatch.shared.match.FitRanges
import app.squigmatch.shared.match.deviceLabel
import app.squigmatch.shared.match.deviceName
import app.squigmatch.shared.match.deviceOptions
import app.squigmatch.shared.match.profileSummary
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.settings.styleChoiceEnabled

import app.squigmatch.shared.ui.theme.glassBackdropPeak
import app.squigmatch.shared.ui.theme.glassPanelAlpha
import app.squigmatch.shared.ui.theme.visibleGallery
import app.squigmatch.shared.ui.theme.schemeFor
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.Surface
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
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.squigmatch.shared.EngineState
import app.squigmatch.android.MainViewModel
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.android.UiState
import app.squigmatch.shared.device.catalogueLine
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.shared.ui.theme.GlassValues
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import app.squigmatch.android.ui.theme.isGlass
import app.squigmatch.shared.update.UpdateCheck
import app.squigmatch.android.update.Updater
import kotlin.math.max

private val StyleOptions = listOf(StyleSpecs.CURRENT, StyleSpecs.GLASS).map { it to StyleSpecs.styleLabel(it) }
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
    match: MatchViewModel,
    onConverterChanged: () -> Unit,
    snackbar: SnackbarHostState,
    jumpToAbout: Boolean,
    onAboutShown: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // Profiles and start-up defaults act on the kind the Match tab shows (the same repository either way).
    val engine = match.state
    val scope = rememberCoroutineScope()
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
            item(key = "defaults") { DefaultsCard(settings, engine, match) }
            item(key = "profiles") {
                ProfilesCard(
                    profiles = settings.profiles,
                    canSave = engine != null,
                    onLoad = match::loadProfile,
                    onSave = { saving = true },
                    onRename = { renaming = it },
                    onDelete = { deleting = it },
                )
            }
            // Rig converter (compare/RigConverter.kt): load or remove the 711 <-> 5128 conversion
            item(key = "converter") { app.squigmatch.android.compare.ConverterSettingsCard(onChanged = onConverterChanged) }
            item(key = "about") { AboutCard(settings, state, vm, say = { text -> scope.launch { snackbar.showSnackbar(text) } }) }
        }
    }

    if (saving) {
        NameDialog(
            title = "Save profile", initial = "", confirm = "Save",
            onConfirm = { match.saveProfile(it); saving = false },
            onDismiss = { saving = false },
        )
    }
    renaming?.let { profile ->
        NameDialog(
            title = "Rename profile", initial = profile.name, confirm = "Rename",
            onConfirm = { match.renameProfile(profile.id, it); renaming = null },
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
                TextButton(onClick = { match.deleteProfile(profile.id); deleting = null }) { Text("Delete") }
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
            StyleOptions.forEach { (key, label) ->
                ToggleButton(
                    checked = settings.style == key, onCheckedChange = { vm.setStyle(key) },
                    enabled = key != StyleSpecs.GLASS || glassOk,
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
        val style = LocalStyle.current
        val systemDark = isSystemInDarkTheme()
        val galleryGlass = if (style.isGlass) style.glass else null
        val gallery = remember(themes.gallery, style.isGlass, settings.theme, systemDark, galleryGlass) {
            visibleGallery(themes.gallery, style.isGlass, settings.theme, systemDark, galleryGlass)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = (maxWidth / 140.dp).toInt().coerceIn(2, 4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                gallery.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { t ->
                            val id = t.id ?: (CUSTOM_PREFIX + t.name)
                            ThemeThumbnailCard(
                                spec = t,
                                selected = (settings.themeId.ifEmpty { "default" }) == id && !(settings.dynamicColour && wallpaperOk),
                                appTheme = settings.theme,
                                systemDark = systemDark,
                                glass = galleryGlass,
                                onClick = { vm.setThemeId(id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        FilledTonalButton(onClick = { editing = true }) { Text("Edit and save themes…") }
        themes.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error))
        }
    }
    if (editing) {
        app.squigmatch.android.ui.theme.ThemeEditorDialog(
            state = themes, controller = vm.themes, currentId = settings.themeId,
            onUse = { vm.setThemeId(it) }, onDismiss = { editing = false; vm.themes.dismissMessage() },
        )
    }
}

/** A small selectable gallery card showing a live mini-app thumbnail for [spec], its name, and 1-4 colourfulness dots. */
@Composable
private fun ThemeThumbnailCard(
    spec: ThemeSpec,
    selected: Boolean,
    appTheme: String,
    systemDark: Boolean,
    glass: GlassValues?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = ThemeSpecs.resolveDark(spec, appTheme, systemDark)
    val trueBlack = ThemeSpecs.resolveBlack(spec, appTheme, dark)
    val previewScheme = remember(spec, dark, trueBlack) { schemeFor(spec, dark, trueBlack) }
    val dots = spec.dots
    val outerScheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val border = if (selected) BorderStroke(2.dp, outerScheme.primary) else BorderStroke(1.dp, outerScheme.outlineVariant)
    val container = if (selected) {
        outerScheme.primary.copy(alpha = 0.08f).compositeOver(outerScheme.surfaceContainerLow)
    } else {
        outerScheme.surfaceContainerLow
    }
    Surface(
        modifier = modifier
            .clip(shape)
            .semantics {
                this.selected = selected
                contentDescription = "${spec.name}, $dots of 4 colourfulness"
            }
            .clickable(role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = container,
        border = border,
    ) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemeThumbnailPreview(
                scheme = previewScheme,
                dark = dark,
                level = spec.colourfulness,
                glass = glass,
                modifier = Modifier.fillMaxWidth().height(68.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = spec.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = outerScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(dots) {
                        Box(Modifier.size(6.dp).background(outerScheme.primary, CircleShape))
                    }
                }
            }
        }
    }
}

/** Mini-app thumbnail drawn in [scheme] for Flat or Glass ([glass] != null, with capped wash blobs and frosted card). */
@Composable
private fun ThemeThumbnailPreview(
    scheme: ColorScheme,
    dark: Boolean,
    level: Int,
    glass: GlassValues?,
    modifier: Modifier = Modifier,
) {
    val thumbShape = RoundedCornerShape(8.dp)
    val peak = remember(scheme, glass, level) {
        if (glass != null) glassBackdropPeak(scheme, glass, level).toFloat() else 0f
    }
    val panelAlpha = remember(scheme, dark, glass, level) {
        if (glass != null) glassPanelAlpha(scheme, dark, glass, level).toFloat() else 1f
    }
    Canvas(modifier.clip(thumbShape).background(scheme.background)) {
        if (glass != null) {
            val reach = max(size.width, size.height)
            val stops = glass.backdrop.stops
            for (b in glass.backdrop.blobs) {
                val c = when (b.role) {
                    "secondary" -> scheme.secondary
                    "tertiary" -> scheme.tertiary
                    else -> scheme.primary
                }
                val centre = Offset((b.x * size.width).toFloat(), (b.y * size.height).toFloat())
                val radius = (b.r * reach).toFloat()
                val brush = Brush.radialGradient(
                    colorStops = Array(stops.size) { i ->
                        val a = if (stops[0] != 0.0) (peak * stops[i] / stops[0]).toFloat() else 0f
                        (i.toFloat() / (stops.size - 1)) to c.copy(alpha = a)
                    },
                    center = centre,
                    radius = radius,
                )
                drawCircle(brush, radius, centre)
            }
        }
        val pad = 8.dp.toPx()
        val cardW = (size.width - 2 * pad).coerceAtLeast(1f)
        val cardH = (size.height - 2 * pad).coerceAtLeast(1f)
        val cardRadius = CornerRadius(6.dp.toPx())
        val cardOffset = Offset(pad, pad)
        val cardSize = Size(cardW, cardH)
        if (glass != null) {
            drawRoundRect(
                color = scheme.surfaceContainerLow.copy(alpha = panelAlpha),
                topLeft = cardOffset,
                size = cardSize,
                cornerRadius = cardRadius,
            )
            val edge = (if (dark) Color.White else scheme.onSurface).copy(alpha = glass.edgeAlpha.toFloat())
            val top = Color.White.copy(alpha = glass.topHighlightAlpha.toFloat())
            drawRoundRect(
                brush = Brush.verticalGradient(listOf(top, edge), startY = pad, endY = pad + cardH),
                topLeft = cardOffset,
                size = cardSize,
                cornerRadius = cardRadius,
                style = Stroke(width = 1.dp.toPx()),
            )
        } else {
            drawRoundRect(
                color = scheme.surfaceContainerLow,
                topLeft = cardOffset,
                size = cardSize,
                cornerRadius = cardRadius,
            )
            drawRoundRect(
                color = scheme.outlineVariant,
                topLeft = cardOffset,
                size = cardSize,
                cornerRadius = cardRadius,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
        val innerX = pad + 8.dp.toPx()
        val bar1Y = pad + 8.dp.toPx()
        val bar1H = 4.dp.toPx()
        val bar2H = 3.5.dp.toPx()
        val innerW = (cardW - 16.dp.toPx()).coerceAtLeast(1f)
        drawRoundRect(
            color = scheme.onSurface,
            topLeft = Offset(innerX, bar1Y),
            size = Size(innerW * 0.60f, bar1H),
            cornerRadius = CornerRadius(bar1H / 2f),
        )
        drawRoundRect(
            color = scheme.onSurfaceVariant,
            topLeft = Offset(innerX, bar1Y + bar1H + 4.dp.toPx()),
            size = Size(innerW * 0.42f, bar2H),
            cornerRadius = CornerRadius(bar2H / 2f),
        )
        val pillH = 10.dp.toPx()
        val pillY = pad + cardH - 8.dp.toPx() - pillH
        val pill1W = (innerW * 0.42f).coerceAtMost(32.dp.toPx())
        val pill2W = (innerW * 0.34f).coerceAtMost(26.dp.toPx())
        val pillGap = 5.dp.toPx()
        drawRoundRect(
            color = scheme.primary,
            topLeft = Offset(innerX, pillY),
            size = Size(pill1W, pillH),
            cornerRadius = CornerRadius(pillH / 2f),
        )
        drawRoundRect(
            color = scheme.secondaryContainer,
            topLeft = Offset(innerX + pill1W + pillGap, pillY),
            size = Size(pill2W, pillH),
            cornerRadius = CornerRadius(pillH / 2f),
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
                Box(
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
private fun DefaultsCard(settings: AppSettings, engine: EngineState?, vm: MatchViewModel) {
    val d = settings.defaults
    val current = engine?.settings
    val bands = d.bands ?: current?.wish?.nBands ?: 10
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
            value = deviceLabel(device, engine?.connected),
            options = deviceOptions(engine?.devices.orEmpty(), engine?.connected),
            optionLabel = { it },
            onSelect = { vm.setDefaultDevice(deviceName(it)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = engine != null,
        )
        SettingsSwitch(
            "Max out", "Follow the target as closely as the device allows: full range, most gain and Q.",
            d.maxOut ?: current?.maxOut ?: false, vm::setDefaultMaxOut,
        )
        SettingsSwitch(
            "Shelf filters", "Use low and high shelves where they help.",
            d.shelves ?: current?.shelvesWish ?: true, vm::setDefaultShelves,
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
private fun AboutCard(settings: AppSettings, state: UiState, vm: MainViewModel, say: (String) -> Unit) {
    val context = LocalContext.current
    val installed = remember { Updater.installedVersion(context) }
    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            say("No app here can open $url.")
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
            Text(it, style = MaterialTheme.typography.bodyMedium, color = glassSafeTextColor(MaterialTheme.colorScheme.error))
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
                check.message, style = MaterialTheme.typography.bodyMedium, color = glassSafeTextColor(MaterialTheme.colorScheme.error),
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
                SheenButton(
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
                modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = name.isNotEmpty(), cornerRadius = 4.dp),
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
