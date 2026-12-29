package app.squigmatch.shared.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.squigmatch.shared.ui.components.LocalSmHasBackdrop
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.smFocusRing
import app.squigmatch.shared.ui.components.smInteraction
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTokens
import app.squigmatch.shared.ui.tokens.ThemeLegibility

private val SWATCHES = listOf(
    "#0B79C4" to "Blue", "#1D4ED8" to "Royal blue", "#6D3FE0" to "Violet", "#A83FD1" to "Purple", "#E8467C" to "Pink", "#E03E52" to "Red",
    "#E8590C" to "Orange", "#E5A100" to "Amber", "#2E8B57" to "Green", "#00A3A3" to "Teal", "#3B82F6" to "Sky blue", "#808080" to "Grey",
)

private fun starter() = ThemeSpec(name = "My theme", seed = "#0B79C4")

private val PANEL_WIDTH: Dp = 640.dp

/**
 * The colour-theme editor. [fullScreen] is the phone's full-screen page, drawn inside its own [SmBackdrop] so Glass
 * looks live inside the Dialog; otherwise it is a panel over the window, which closes once a theme is used.
 * [showModeFields]: "Light or dark" and "True black", which do nothing where the app picks the mode itself.
 * [onPreview] is told what is being edited, so the window behind can show it (the caller drops it on [onDismiss]).
 * [startNew] begins a new theme from the current one. [check] lists the looks in which a theme does not read.
 */
@Composable
fun ThemeEditorDialog(
    state: ThemeState,
    controller: ThemeController,
    currentId: String,
    showModeFields: Boolean,
    onUse: (String) -> Unit,
    onDismiss: () -> Unit,
    fullScreen: Boolean = true,
    startNew: Boolean = false,
    onPreview: (ThemeSpec) -> Unit = {},
    check: (ThemeSpec) -> List<String> = ThemeLegibility::failingLooks,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val isGlass = t.glass
    // a themes file that could not be read before is tried again, so names and themes are those on disk
    val opened = remember { controller.reload(); controller.state.value }
    var loadedId by remember { mutableStateOf(if (startNew) "" else if (opened.find(currentId) != null) currentId else controller.fallbackId) }
    var spec by remember {
        mutableStateOf(
            if (startNew) (opened.find(currentId) ?: starter()).copy(name = ThemeLibrary.freeName(opened.custom, "My theme"), id = null, legacy = false, level = null)
            else opened.find(loadedId)?.takeUnless { it.legacy } ?: opened.find("default") ?: starter(),
        )
    }
    var naming by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val isCustom = loadedId.startsWith(CUSTOM_PREFIX)
    val customName = loadedId.removePrefix(CUSTOM_PREFIX)
    // a preset used as it is keeps its own id and level; anything else is checked as it would be saved
    val loaded = state.find(loadedId)
    val untouched = loaded != null && loaded.toJson() == spec.copy(name = loaded.name).toJson()
    val checked = if (loaded != null && untouched) loaded else spec.copy(id = null, legacy = false, level = null)
    val unreadable = remember(checked) { check(checked) }
    val readable = unreadable.isEmpty()
    LaunchedEffect(checked) { onPreview(checked) }

    fun load(id: String) {
        loadedId = id
        spec = state.find(id) ?: starter()
        note = null
    }

    fun saved(name: String, ok: Boolean) {
        if (ok) { loadedId = CUSTOM_PREFIX + ThemeLibrary.clean(name); spec = spec.copy(name = ThemeLibrary.clean(name)) }
        note = if (ok) "Saved \"${ThemeLibrary.clean(name)}\"." else "That name can't be used, or the theme couldn't be saved."
    }

    fun use(id: String) {
        onUse(id)
        if (!fullScreen) onDismiss()
    }

    val panes: @Composable ColumnScope.() -> Unit = {
        state.message?.let { SmText(it, color = t.bad, size = d.small, maxLines = 3) }
        SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
            SmText("Load", weight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                (state.presets + state.custom).forEach { th ->
                    val id = th.id ?: (CUSTOM_PREFIX + th.name)
                    SmChip(th.name, selected = loadedId == id, onClick = { load(id) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmButton("Save as…", { naming = "save" }, enabled = readable, horizontalPadding = 10.dp)
                SmButton("Rename", { naming = "rename" }, enabled = isCustom, horizontalPadding = 10.dp)
                SmButton(
                    "Duplicate",
                    {
                        val name = controller.duplicate(if (isCustom) customName else spec.name, spec)
                        saved(name.orEmpty(), name != null)
                    },
                    enabled = readable,
                    horizontalPadding = 10.dp,
                )
                SmButton("Delete", { confirmDelete = true }, enabled = isCustom, horizontalPadding = 10.dp)
            }
            if (!isCustom && loadedId.isNotEmpty()) {
                SmText(
                    "Built-in presets can't be changed. Edit one and use Save as… to keep your own version.",
                    color = t.tx2, size = d.small, maxLines = 3,
                )
            }
            note?.let { SmText(it, color = t.acText, size = d.small, maxLines = 2) }
        }

        SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 14.dp) {
            SmButton("Randomise", { spec = ThemeRandom.next(spec).copy(name = spec.name); note = null }, icon = Icons.Rounded.Casino, tooltip = "A random colour and style")
            SeedEditor("Primary colour", spec.seed, true, { spec = spec.copy(seed = it) }, null)
            SeedEditor(
                "Secondary colour (optional)", spec.secondary ?: spec.seed, spec.secondary != null,
                { spec = spec.copy(secondary = it) }, { on -> spec = spec.copy(secondary = if (on) spec.seed else null) },
            )
            SeedEditor(
                "Tertiary colour (optional)", spec.tertiary ?: spec.seed, spec.tertiary != null,
                { spec = spec.copy(tertiary = it) }, { on -> spec = spec.copy(tertiary = if (on) spec.seed else null) },
            )
        }

        SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
            Choice("Style", listOf("standard" to "Standard", "colourful" to "Colourful", "mono" to "Mono"), spec.variant) { spec = spec.copy(variant = it) }
            Choice("Contrast", listOf("standard" to "Standard", "medium" to "Medium", "high" to "High"), spec.contrast) { spec = spec.copy(contrast = it) }
            if (showModeFields) {
                Choice("Light or dark", listOf("system" to "System", "light" to "Light", "dark" to "Dark"), spec.mode) { spec = spec.copy(mode = it) }
                SmSwitchRow(
                    label = "True black",
                    hint = "Pure black backgrounds in the dark theme (OLED).",
                    checked = spec.trueBlack,
                    onCheckedChange = { spec = spec.copy(trueBlack = it) },
                )
            }
        }

        SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
            SmText("Preview", weight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Preview(spec, dark = false, black = false, isGlass = isGlass, Modifier.weight(1f))
                // True black only where the app follows it
                Preview(spec, dark = true, black = showModeFields && spec.trueBlack, isGlass = isGlass, Modifier.weight(1f))
            }
            ThemeLegibility.warning(unreadable)?.let { SmText(it, color = t.bad, size = d.small, maxLines = 4) }
            SmButton(
                text = if (state.find(loadedId)?.legacy == true) "Use the standard colours" else "Use this theme",
                onClick = {
                    val id = loadedId
                    val preset = state.find(id)
                    val edited = preset == null || preset.toJson() != spec.copy(name = preset.name).toJson()
                    if (edited && !isCustom) {
                        naming = "use"
                    } else if (edited && !controller.saveAs(customName, spec, replace = true)) {
                        note = "The theme couldn't be saved."
                    } else {
                        use(id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                kind = SmButtonKind.Primary,
                enabled = readable,
            )
        }
    }

    if (fullScreen) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CompositionLocalProvider(LocalSmHasBackdrop provides false) {
                SmBackdrop(Modifier.fillMaxSize()) {
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentColor = t.tx,
                        modifier = Modifier.fillMaxSize(),
                        topBar = {
                            Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.padding(start = 12.dp)) {
                                    SmButton(null, onDismiss, icon = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close")
                                }
                                SmPhoneBar(title = "Colour themes", modifier = Modifier.weight(1f))
                            }
                        },
                    ) { padding ->
                        Column(
                            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            content = panes,
                        )
                    }
                }
            }
        }
    } else {
        // the window behind is the preview, to be looked at: a click on it must not throw the edits away
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnClickOutside = false)) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = PANEL_WIDTH).fillMaxWidth().heightIn(max = 760.dp), contentPadding = 20.dp, spacing = 12.dp, opaque = true) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        SmText(if (startNew) "New theme" else "Edit theme", Modifier.weight(1f), size = 18.sp, weight = FontWeight.SemiBold)
                        SmButton(null, onDismiss, icon = Icons.Rounded.Close, tooltip = "Cancel", contentDescription = "Close the theme editor")
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = panes)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { SmButton("Cancel", onDismiss) }
                }
            }
        }
    }

    when (naming) {
        "save", "use", "rename" -> {
            val renaming = naming == "rename"
            var name by remember(naming) { mutableStateOf(if (renaming) customName else if (isCustom) customName else spec.name) }
            val taken = ThemeLibrary.nameTaken(state.custom, ThemeLibrary.clean(name), except = if (renaming) customName else null)
            val okAction = {
                if (renaming) {
                    val ok = controller.rename(customName, name)
                    if (ok) {
                        val newId = CUSTOM_PREFIX + ThemeLibrary.clean(name)
                        if (currentId == loadedId) onUse(newId)
                        loadedId = newId; spec = spec.copy(name = ThemeLibrary.clean(name))
                    }
                    naming = null
                } else {
                    val ok = controller.saveAs(name, spec, replace = taken)
                    // the file, read only now, holds a theme of this name: the dialog stays and says it would be replaced
                    val unwarned = !ok && !taken && ThemeLibrary.nameTaken(controller.state.value.custom, ThemeLibrary.clean(name))
                    if (!unwarned) {
                        val andUse = naming == "use"
                        saved(name, ok)
                        naming = null
                        if (ok && andUse) use(loadedId)
                    }
                }
            }
            Dialog(onDismissRequest = { naming = null }) {
                CompositionLocalProvider(LocalSmInDialog provides true) {
                    SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                        SmText(if (renaming) "Rename theme" else "Save theme as", size = 16.sp, weight = FontWeight.SemiBold)
                        SmLabelled("Name") {
                            SmField(
                                value = name,
                                onValueChange = { name = it.take(ThemeSpecs.MAX_NAME) },
                                modifier = Modifier.fillMaxWidth(),
                                mono = false,
                                align = TextAlign.Start,
                                label = "Name",
                                onEnter = { if (name.isNotBlank() && !(renaming && taken) && (renaming || readable)) okAction() },
                            )
                        }
                        if (taken && !renaming) SmText("This replaces your theme of that name.", color = t.tx2, size = d.small)
                        if (taken && renaming) SmText("That name is taken.", color = t.bad, size = d.small)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            SmButton("Cancel", { naming = null })
                            SmButton(if (renaming) "Rename" else "Save", okAction, kind = SmButtonKind.Primary, enabled = name.isNotBlank() && !(renaming && taken) && (renaming || readable))
                        }
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        Dialog(onDismissRequest = { confirmDelete = false }) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                    SmText("Delete \"$customName\"?", size = 16.sp, weight = FontWeight.SemiBold)
                    SmText("This can't be undone.", color = t.tx2, size = d.small)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        SmButton("Cancel", { confirmDelete = false })
                        SmButton(
                            "Delete",
                            {
                                if (controller.delete(customName)) {
                                    if (currentId == loadedId) onUse(controller.fallbackId)
                                    load(controller.fallbackId)
                                } else note = "The theme couldn't be deleted."
                                confirmDelete = false
                            },
                            kind = SmButtonKind.Primary,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeedEditor(title: String, hex: String, enabled: Boolean, onChange: (String) -> Unit, onToggle: ((Boolean) -> Unit)?) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val hsl = Tonal.hexToHsl(hex)
    var text by remember(hex) { mutableStateOf(hex) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SmText(title, Modifier.weight(1f), weight = FontWeight.SemiBold)
            if (onToggle != null) SmSwitch(checked = enabled, onCheckedChange = onToggle)
        }
        if (enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SWATCHES.forEach { (c, name) ->
                    val source = remember { MutableInteractionSource() }
                    Box(
                        Modifier.size(34.dp).smFocusRing(source.smInteraction().focused, 17.dp, t.acText)
                            .clip(CircleShape).background(Color(argb(c)))
                            .border(1.dp, t.line2, CircleShape)
                            .selectable(c.equals(hex, true), source, LocalIndication.current, role = Role.RadioButton) { onChange(c) }
                            .semantics { contentDescription = "$title: $name" },
                    ) {
                        if (c.equals(hex, true)) Box(Modifier.align(Alignment.Center).size(12.dp).background(Color.White, CircleShape))
                    }
                }
            }
            SmText("Hue", color = t.tx2, size = d.small)
            SmSlider(
                value = hsl[0].toFloat(),
                onValueChange = { onChange(Tonal.rgbToHex(Tonal.hslToRgb(it.toDouble(), hsl[1].coerceAtLeast(0.05), 0.5))) },
                valueRange = 0f..359f,
                contentDescription = "$title hue",
            )
            SmText("Saturation", color = t.tx2, size = d.small)
            SmSlider(
                value = hsl[1].toFloat(),
                onValueChange = { onChange(Tonal.rgbToHex(Tonal.hslToRgb(hsl[0], it.toDouble(), 0.5))) },
                valueRange = 0f..1f,
                contentDescription = "$title saturation",
            )
            SmLabelled("Hex code") {
                SmField(
                    value = text,
                    onValueChange = { v ->
                        text = v.take(7)
                        ThemeSpecs.cleanHex(if (v.startsWith("#")) v else "#$v")?.let(onChange)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    mono = true,
                    align = TextAlign.Start,
                    label = "$title hex code",
                )
            }
            if (ThemeSpecs.cleanHex(if (text.startsWith("#")) text else "#$text") == null) {
                SmText("Enter a valid #RRGGBB hex colour.", color = t.bad, size = d.small)
            }
        }
    }
}

@Composable
private fun Choice(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    SmLabelled(title) {
        SmSegmented(
            options = options.map { it.second },
            selected = options.indexOfFirst { it.first == selected }.coerceAtLeast(0),
            onSelect = { onSelect(options[it].first) },
            modifier = Modifier.fillMaxWidth(),
            equalWidth = true,
        )
    }
}

/** A live preview card built directly from [SmTokens] so previews match the actual app. */
@Composable
private fun Preview(spec: ThemeSpec, dark: Boolean, black: Boolean, isGlass: Boolean, modifier: Modifier) {
    val mode = if (!dark) SmMode.Light else if (black) SmMode.Black else SmMode.Dark
    val material = if (isGlass) SmMaterial.Glass else SmMaterial.Flat
    val pt = remember(spec, mode, material) { SmTokens.of(spec, mode, material) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.clip(shape).background(pt.bg, shape).border(1.dp, pt.line2, shape).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SmText(if (dark) "Dark" else "Light", color = pt.tx, size = 12.sp, weight = FontWeight.SemiBold)
        Column(
            Modifier.fillMaxWidth()
                .background(if (pt.glass) pt.glassFill else pt.s1, RoundedCornerShape(8.dp))
                .border(1.dp, if (pt.glass) pt.glassLine else pt.line, RoundedCornerShape(8.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            SmText("Card", color = pt.tx, size = 12.sp, weight = FontWeight.SemiBold)
            SmText("Secondary text", color = pt.tx2, size = 10.5.sp)
            LinearProgressIndicator(
                progress = { 0.6f },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = pt.acText,
                trackColor = pt.track,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.background(pt.ac, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                SmText("Button", color = pt.onAc, size = 11.sp, weight = FontWeight.Medium)
            }
            Box(Modifier.background(pt.acs, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 5.dp)) {
                SmText("Chip", color = pt.onAcs, size = 11.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(pt.ac, pt.acs, pt.sourceCurve, pt.s2).forEach {
                Box(Modifier.weight(1f).height(16.dp).background(it, RoundedCornerShape(4.dp)).border(1.dp, pt.line, RoundedCornerShape(4.dp)))
            }
        }
    }
}
