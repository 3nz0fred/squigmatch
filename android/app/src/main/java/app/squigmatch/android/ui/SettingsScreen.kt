package app.squigmatch.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.UiState
import app.squigmatch.android.compare.ConverterSettingsCard
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.shared.ui.theme.ThemeEditorDialog
import app.squigmatch.android.ui.theme.isGlass
import app.squigmatch.android.update.Updater
import app.squigmatch.shared.device.catalogueLine
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.settings.styleChoiceEnabled
import app.squigmatch.shared.settings.ui.ProfileAsk
import app.squigmatch.shared.settings.ui.ProfileDialog
import app.squigmatch.shared.settings.ui.ProfilesSection
import app.squigmatch.shared.settings.ui.SettingsConfirmDialog
import app.squigmatch.shared.settings.ui.StartupDefaultsSection
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.visibleGallery
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTokens
import app.squigmatch.shared.update.UpdateCheck
import kotlinx.coroutines.launch

private val StyleOptions = listOf(StyleSpecs.CURRENT, StyleSpecs.GLASS).map { it to StyleSpecs.styleLabel(it) }
private val ThemeOptions = listOf("system" to "System", "light" to "Light", "dark" to "Dark", "black" to "Black")
private const val ABOUT_ITEM = 4

/** The Settings screen: appearance, defaults for the app's start, saved profiles, converter, and about & updates. */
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
    val t = LocalSmTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var asking by remember { mutableStateOf<ProfileAsk?>(null) }

    LaunchedEffect(jumpToAbout) {
        if (jumpToAbout) {
            listState.animateScrollToItem(ABOUT_ITEM)
            onAboutShown()
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.resumeUpdate()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = t.tx,
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = 12.dp)) {
                    SmButton(null, onBack, icon = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                SmPhoneBar(title = "Settings", modifier = Modifier.weight(1f))
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp, top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "appearance") { AppearanceCard(settings, vm) }
            item(key = "defaults") { SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) { StartupDefaultsSection(settings.defaults, match.state, match) } }
            item(key = "profiles") {
                SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) { ProfilesSection(settings.profiles, match, onAsk = { asking = it }) }
            }
            item(key = "converter") { ConverterSettingsCard(onChanged = onConverterChanged) }
            item(key = "about") { AboutCard(settings, state, vm, say = { text -> scope.launch { snackbar.showSnackbar(text) } }) }
        }
    }

    asking?.let { ProfileDialog(it, match, onDone = { asking = null }) }
    if (state.needsInstallPermission) {
        SettingsConfirmDialog(
            title = "Allow installs",
            body = "Android only lets SquigMatch install an update once you allow it. On the next page, turn on " +
                "\"Allow from this source\". Then come back here and the update carries on.",
            confirmLabel = "Open settings",
            dismissLabel = "Not now",
            onConfirm = {
                vm.confirmInstallPermission()
                context.startActivity(Updater.unknownSourcesIntent(context))
            },
            onDismiss = vm::cancelInstallPermission,
        )
    }
}

@Composable
private fun AppearanceCard(settings: AppSettings, vm: MainViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val themes by vm.themes.state.collectAsState()
    LaunchedEffect(Unit) { vm.themes.reload() }   // a themes file that could not be read before
    var editing by remember { mutableStateOf(false) }
    val wallpaperOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        SmText("Appearance", size = 17.sp, weight = FontWeight.SemiBold)
        val glassOk = styleChoiceEnabled(vm.glassValues)
        SmLabelled("Style") {
            SmSegmented(
                options = StyleOptions.map { it.second },
                selected = StyleOptions.indexOfFirst { it.first == settings.style }.coerceAtLeast(0),
                onSelect = { idx ->
                    val key = StyleOptions[idx].first
                    if (key != StyleSpecs.GLASS || glassOk) vm.setStyle(key)
                },
                modifier = Modifier.fillMaxWidth(),
                equalWidth = true,
            )
        }
        if (!glassOk) {
            SmText("Glass isn't available: the style values couldn't be read.", color = t.tx2, size = d.small, maxLines = 2)
        }
        SmLabelled("Theme") {
            SmSegmented(
                options = ThemeOptions.map { it.second },
                selected = ThemeOptions.indexOfFirst { it.first == settings.theme }.coerceAtLeast(0),
                onSelect = { vm.setTheme(ThemeOptions[it].first) },
                modifier = Modifier.fillMaxWidth(),
                equalWidth = true,
            )
        }
        SmSwitchRow(
            label = "Wallpaper colours",
            hint = if (wallpaperOk) "Buttons, bars, cards and highlights take colours from your wallpaper."
            else "Needs Android 12 or newer (this phone runs Android ${Build.VERSION.RELEASE}).",
            checked = settings.dynamicColour && wallpaperOk,
            onCheckedChange = vm::setDynamicColour,
            enabled = wallpaperOk,
        )
        SchemeSwatches()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SmText("Colour theme", weight = FontWeight.SemiBold)
            SmText(
                if (settings.dynamicColour && wallpaperOk) "Wallpaper colours are on. Choosing a colour theme turns them off."
                else "Presets and your own themes. Saved themes appear here.",
                color = t.tx2, size = d.small, maxLines = 2,
            )
        }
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
                        row.forEach { spec ->
                            val id = spec.id ?: (CUSTOM_PREFIX + spec.name)
                            ThemeThumbnailCard(
                                spec = spec,
                                selected = (settings.themeId.ifEmpty { "default" }) == id && !(settings.dynamicColour && wallpaperOk),
                                appTheme = settings.theme,
                                systemDark = systemDark,
                                isGlass = style.isGlass,
                                onClick = { vm.setThemeId(id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        SmButton("Edit and save themes…", { editing = true }, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal)
        themes.message?.let { SmText(it, color = t.bad, size = d.small, maxLines = 3) }
    }
    if (editing) {
        ThemeEditorDialog(
            state = themes, controller = vm.themes, currentId = settings.themeId, showModeFields = true,
            onUse = { vm.setThemeId(it) }, onDismiss = { editing = false; vm.themes.dismissMessage() },
        )
    }
}

/** A small selectable gallery card showing a live [SmTokens] mini-app thumbnail for [spec]. */
@Composable
private fun ThemeThumbnailCard(
    spec: ThemeSpec,
    selected: Boolean,
    appTheme: String,
    systemDark: Boolean,
    isGlass: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outer = LocalSmTokens.current
    val dark = ThemeSpecs.resolveDark(spec, appTheme, systemDark)
    val trueBlack = ThemeSpecs.resolveBlack(spec, appTheme, dark)
    val mode = if (!dark) SmMode.Light else if (trueBlack) SmMode.Black else SmMode.Dark
    val material = if (isGlass) SmMaterial.Glass else SmMaterial.Flat
    val previewTokens = remember(spec, mode, material) { SmTokens.of(spec, mode, material) }
    val dots = spec.dots
    val shape = RoundedCornerShape(10.dp)
    val borderColor = if (selected) outer.acOutline else outer.line2
    val borderWidth = if (selected) 2.dp else 1.dp
    val container = if (selected) outer.acs.copy(alpha = 0.35f) else outer.s2
    Column(
        modifier = modifier
            .clip(shape)
            .background(container, shape)
            .border(borderWidth, borderColor, shape)
            .semantics {
                this.selected = selected
                contentDescription = "${spec.name}, $dots of 4 colourfulness"
            }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemeThumbnailPreview(
            tokens = previewTokens,
            modifier = Modifier.fillMaxWidth().height(68.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SmText(spec.name, Modifier.weight(1f), size = 12.sp, weight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(dots) { Box(Modifier.size(5.dp).background(outer.ac, CircleShape)) }
            }
        }
    }
}

/** Mini-app thumbnail drawn directly from [SmTokens] so it matches the actual app in Flat and Glass. */
@Composable
private fun ThemeThumbnailPreview(tokens: SmTokens, modifier: Modifier = Modifier) {
    val thumbShape = RoundedCornerShape(8.dp)
    Canvas(modifier.clip(thumbShape).background(tokens.bg)) {
        if (tokens.glass) {
            val w = size.width
            val h = size.height
            drawCircle(
                Brush.radialGradient(listOf(tokens.washA, Color.Transparent), Offset(w * 0.15f, h * 0.15f), w * 0.9f),
                w * 0.9f, Offset(w * 0.15f, h * 0.15f),
            )
            drawCircle(
                Brush.radialGradient(listOf(tokens.washB, Color.Transparent), Offset(w * 0.9f, h * 0.9f), w * 0.9f),
                w * 0.9f, Offset(w * 0.9f, h * 0.9f),
            )
        }
        val pad = 7.dp.toPx()
        val cardW = (size.width - 2 * pad).coerceAtLeast(1f)
        val cardH = (size.height - 2 * pad).coerceAtLeast(1f)
        val r = CornerRadius(6.dp.toPx())
        val tl = Offset(pad, pad)
        val sz = Size(cardW, cardH)
        drawRoundRect(if (tokens.glass) tokens.glassFill else tokens.s1, tl, sz, r)
        drawRoundRect(if (tokens.glass) tokens.glassLine else tokens.line, tl, sz, r, style = Stroke(1.dp.toPx()))
        val ix = pad + 7.dp.toPx()
        val iw = (cardW - 14.dp.toPx()).coerceAtLeast(1f)
        drawRoundRect(tokens.tx, Offset(ix, pad + 8.dp.toPx()), Size(iw * 0.6f, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
        drawRoundRect(tokens.tx2, Offset(ix, pad + 16.dp.toPx()), Size(iw * 0.4f, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
        val ph = 10.dp.toPx()
        val py = pad + cardH - 7.dp.toPx() - ph
        drawRoundRect(tokens.ac, Offset(ix, py), Size((iw * 0.42f).coerceAtMost(32.dp.toPx()), ph), CornerRadius(ph / 2))
        drawRoundRect(tokens.acs, Offset(ix + (iw * 0.42f).coerceAtMost(32.dp.toPx()) + 5.dp.toPx(), py), Size((iw * 0.34f).coerceAtMost(26.dp.toPx()), ph), CornerRadius(ph / 2))
    }
}

/** Current design-token swatches laid out with equal weights so the caption never overflows on 360dp. */
@Composable
private fun SchemeSwatches() {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SmText("Current colours", color = t.tx2, size = d.small)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Accent" to t.ac, "Tonal" to t.acs, "Source" to t.sourceCurve, "Panel" to t.s2).forEach { (name, colour) ->
                Box(
                    Modifier.weight(1f).height(30.dp)
                        .background(colour, RoundedCornerShape(8.dp))
                        .border(1.dp, t.line2, RoundedCornerShape(8.dp))
                        .semantics { contentDescription = "$name colour" },
                )
            }
        }
    }
}

@Composable
private fun AboutCard(settings: AppSettings, state: UiState, vm: MainViewModel, say: (String) -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val context = LocalContext.current
    val installed = remember { Updater.installedVersion(context) }
    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            say("No app here can open $url.")
        }
    }

    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        SmText("About & updates", size = 17.sp, weight = FontWeight.SemiBold)
        InfoRow("Version", installed)
        InfoRow("Licence", "MIT")
        InfoRow("GitHub", Updater.REPO_PAGE.removePrefix("https://"), onClick = { openUrl(Updater.REPO_PAGE) })
        HorizontalDivider(color = t.line)

        val catalogue by vm.catalogue.collectAsState()
        LaunchedEffect(Unit) { vm.loadCatalogue() }
        SmText("Supported devices", weight = FontWeight.SemiBold)
        SmText(catalogue.status?.let(::catalogueLine) ?: "Built-in device list", color = t.tx2, size = d.small)
        catalogue.status?.error?.let { SmText(it, color = t.bad, size = d.small, maxLines = 3) }
        SmButton("Check for new devices", vm::checkCatalogue, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal, enabled = !catalogue.checking)
        if (catalogue.checking) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)), color = t.acText, trackColor = t.track)
        HorizontalDivider(color = t.line)

        SmLabelled("Update channel") {
            val ch = listOf("stable" to "Stable", "beta" to "Beta")
            SmSegmented(
                options = ch.map { it.second },
                selected = ch.indexOfFirst { it.first == settings.updateChannel }.coerceAtLeast(0),
                onSelect = { vm.setUpdateChannel(ch[it].first) },
                modifier = Modifier.fillMaxWidth(),
                equalWidth = true,
            )
        }
        SmSwitchRow(
            label = "Check for updates on start",
            hint = "Look once each time the app starts and offer to update.",
            checked = settings.checkUpdatesOnStart,
            onCheckedChange = vm::setCheckUpdatesOnStart,
        )

        val check = state.updateCheck
        SmButton(
            "Check now", vm::checkForUpdates, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal,
            enabled = check !is UpdateCheck.Checking && !state.downloading,
        )

        when (check) {
            UpdateCheck.Idle -> Unit
            UpdateCheck.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                SmText("Checking…", size = d.small)
            }
            is UpdateCheck.Current -> SmText("You have the latest version (${check.installed}).", color = t.ok, size = d.small)
            is UpdateCheck.Failed -> SmText(check.message, color = t.bad, size = d.small, maxLines = 3)
            is UpdateCheck.Available -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmText("SquigMatch ${check.release.version} is available. You have $installed.", weight = FontWeight.SemiBold, maxLines = 2)
                SmButton("What's new", { openUrl(check.release.pageUrl) }, horizontalPadding = 12.dp)
                if (state.downloading) {
                    val p = state.downloadProgress
                    if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)), color = t.acText, trackColor = t.track)
                    else LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)), color = t.acText, trackColor = t.track)
                }
                SmButton(
                    if (state.downloading) "Downloading…" else "Update now",
                    vm::installUpdate, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, enabled = !state.downloading,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
    ) {
        SmText(label, weight = FontWeight.Medium)
        SmText(value, color = if (onClick != null) t.acText else t.tx2, size = d.small)
    }
}
