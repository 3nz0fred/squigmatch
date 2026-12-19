package app.squigmatch.android.ui.theme

import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.ThemeLibrary
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.ThemeState
import app.squigmatch.shared.ui.theme.Tonal
import app.squigmatch.shared.ui.theme.argb

import androidx.compose.foundation.BorderStroke
import app.squigmatch.android.ui.StyledSwitch
import app.squigmatch.android.ui.StyledSlider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.squigmatch.shared.ui.theme.schemeFor

private val SWATCHES = listOf(
    "#0B79C4", "#1D4ED8", "#6D3FE0", "#A83FD1", "#E8467C", "#E03E52",
    "#E8590C", "#E5A100", "#2E8B57", "#00A3A3", "#3B82F6", "#808080",
)

private fun starter() = ThemeSpec(name = "My theme", seed = "#0B79C4")

/**
 * Full-screen colour-theme editor: pick the seed (palette, hue and saturation sliders, or a hex code), optional
 * secondary and tertiary seeds, contrast, light/dark and true black; watch it live in light and dark; then
 * save, load, rename, duplicate or delete your own themes beside the presets. [currentId] is the theme in use;
 * [onUse] gets the id of the theme the user wants to use.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThemeEditorDialog(
    state: ThemeState,
    controller: ThemeController,
    currentId: String,
    onUse: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var loadedId by remember { mutableStateOf(if (state.find(currentId) != null) currentId else "default") }
    var spec by remember { mutableStateOf(state.find(loadedId)?.takeUnless { it.legacy } ?: state.find("default") ?: starter()) }
    var naming by remember { mutableStateOf<String?>(null) }      // "save" | "rename" while the name dialog shows
    var confirmDelete by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val isCustom = loadedId.startsWith(CUSTOM_PREFIX)
    val customName = loadedId.removePrefix(CUSTOM_PREFIX)

    fun load(id: String) {
        loadedId = id
        spec = state.find(id) ?: starter()
        note = null
    }

    fun saveAs(name: String) {
        val ok = controller.update { ThemeLibrary.saveAs(it, name, spec) }
        if (ok) { loadedId = CUSTOM_PREFIX + ThemeLibrary.clean(name); spec = spec.copy(name = ThemeLibrary.clean(name)) }
        note = if (ok) "Saved \"${ThemeLibrary.clean(name)}\"." else "That name can't be used, or the theme couldn't be saved."
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text("Colour themes") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close") }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Text("Load", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (state.presets + state.custom).forEach { t ->
                        val id = t.id ?: (CUSTOM_PREFIX + t.name)
                        FilterChip(selected = loadedId == id, onClick = { load(id) }, label = { Text(t.name) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { naming = "save" }) { Text("Save as…") }
                    TextButton(onClick = { naming = "rename" }, enabled = isCustom) { Text("Rename") }
                    TextButton(
                        onClick = {
                            val name = ThemeLibrary.duplicateName(state.custom, if (isCustom) customName else spec.name)
                            saveAs(name)
                        },
                    ) { Text("Duplicate") }
                    TextButton(onClick = { confirmDelete = true }, enabled = isCustom) { Text("Delete") }
                }
                if (!isCustom) {
                    Text(
                        "Built-in presets can't be changed. Edit one and use Save as… to keep your own version.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                SeedEditor("Primary colour", spec.seed, true, { spec = spec.copy(seed = it) }, null)
                SeedEditor(
                    "Secondary colour (optional)", spec.secondary ?: spec.seed, spec.secondary != null,
                    { spec = spec.copy(secondary = it) }, { on -> spec = spec.copy(secondary = if (on) spec.seed else null) },
                )
                SeedEditor(
                    "Tertiary colour (optional)", spec.tertiary ?: spec.seed, spec.tertiary != null,
                    { spec = spec.copy(tertiary = it) }, { on -> spec = spec.copy(tertiary = if (on) spec.seed else null) },
                )

                Choice("Style", listOf("standard" to "Standard", "colourful" to "Colourful", "mono" to "Mono"), spec.variant) { spec = spec.copy(variant = it) }
                Choice("Contrast", listOf("standard" to "Standard", "medium" to "Medium", "high" to "High"), spec.contrast) { spec = spec.copy(contrast = it) }
                Choice("Light or dark", listOf("system" to "Follow Settings", "light" to "Light", "dark" to "Dark"), spec.mode) { spec = spec.copy(mode = it) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("True black", style = MaterialTheme.typography.titleMedium)
                        Text("Pure black backgrounds in the dark theme (OLED).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StyledSwitch(checked = spec.trueBlack, onCheckedChange = { spec = spec.copy(trueBlack = it) })
                }

                Text("Preview", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Preview(spec, dark = false, Modifier.weight(1f))
                    Preview(spec, dark = true, Modifier.weight(1f))
                }
                SheenButton(
                    onClick = {
                        val id = loadedId
                        val preset = state.find(id)
                        // an unsaved edit of a preset or saved theme: keep it before using it
                        val edited = preset == null || preset.toJson() != spec.copy(name = preset.name).toJson()
                        if (edited && !isCustom) { naming = "save" } else {
                            if (edited) controller.update { ThemeLibrary.saveAs(it, customName, spec) }
                            onUse(id)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(if (state.find(loadedId)?.legacy == true) "Use the standard colours" else "Use this theme") }
            }
        }
    }

    when (naming) {
        "save", "rename" -> {
            val renaming = naming == "rename"
            var name by remember(naming) { mutableStateOf(if (renaming) customName else if (isCustom) customName else spec.name) }
            val taken = ThemeLibrary.nameTaken(state.custom, ThemeLibrary.clean(name), except = if (renaming) customName else null)
            AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = { naming = null },
                title = { Text(if (renaming) "Rename theme" else "Save theme as") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = name, onValueChange = { name = it.take(ThemeSpecs.MAX_NAME) }, singleLine = true,
                            label = { Text("Name") }, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = name.isNotEmpty(), cornerRadius = 4.dp),
                        )
                        if (taken && !renaming) Text("This replaces your theme of that name.", style = MaterialTheme.typography.bodySmall)
                        if (taken && renaming) Text("That name is taken.", style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error))
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = name.isNotBlank() && !(renaming && taken),
                        onClick = {
                            if (renaming) {
                                val ok = controller.update { ThemeLibrary.rename(it, customName, name) }
                                if (ok) {
                                    val newId = CUSTOM_PREFIX + ThemeLibrary.clean(name)
                                    if (currentId == loadedId) onUse(newId)
                                    loadedId = newId; spec = spec.copy(name = ThemeLibrary.clean(name))
                                }
                            } else saveAs(name)
                            naming = null
                        },
                    ) { Text(if (renaming) "Rename" else "Save") }
                },
                dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
            )
        }
    }
    if (confirmDelete) {
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"$customName\"?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    controller.update { ThemeLibrary.delete(it, customName) }
                    if (currentId == loadedId) onUse("default")
                    load("default"); confirmDelete = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeedEditor(title: String, hex: String, enabled: Boolean, onChange: (String) -> Unit, onToggle: ((Boolean) -> Unit)?) {
    val hsl = Tonal.hexToHsl(hex)
    var text by remember(hex) { mutableStateOf(hex) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (onToggle != null) StyledSwitch(checked = enabled, onCheckedChange = onToggle)
        }
        if (enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SWATCHES.forEach { c ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(argb(c)))
                            .clickable { onChange(c) },
                    ) {
                        if (c.equals(hex, true)) Box(Modifier.align(Alignment.Center).size(12.dp).background(Color.White, CircleShape))
                    }
                }
            }
            Text("Hue", style = MaterialTheme.typography.labelMedium)
            StyledSlider(
                value = hsl[0].toFloat(), onValueChange = { onChange(Tonal.rgbToHex(Tonal.hslToRgb(it.toDouble(), hsl[1].coerceAtLeast(0.05), 0.5))) },
                valueRange = 0f..359f,
            )
            Text("Saturation", style = MaterialTheme.typography.labelMedium)
            StyledSlider(
                value = hsl[1].toFloat(), onValueChange = { onChange(Tonal.rgbToHex(Tonal.hslToRgb(hsl[0], it.toDouble(), 0.5))) },
                valueRange = 0f..1f,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { v ->
                    text = v.take(7)
                    ThemeSpecs.cleanHex(if (v.startsWith("#")) v else "#$v")?.let(onChange)
                },
                singleLine = true, label = { Text("Hex code") },
                isError = ThemeSpecs.cleanHex(if (text.startsWith("#")) text else "#$text") == null,
                modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = text.isNotEmpty(), cornerRadius = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Choice(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEach { (key, label) ->
                ToggleButton(
                    checked = selected == key, onCheckedChange = { onSelect(key) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label, maxLines = 1) }
            }
        }
    }
}

/** A small mock-up of the app (card, button, chip, switch, slider, progress) in [spec]'s light or dark scheme. */
@Composable
private fun Preview(spec: ThemeSpec, dark: Boolean, modifier: Modifier) {
    val scheme = remember(spec, dark) { schemeFor(spec, dark, spec.trueBlack) }
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier, color = scheme.surface, shape = MaterialTheme.shapes.large, border = BorderStroke(1.dp, scheme.outlineVariant)) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (dark) "Dark" else "Light", style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                Card(colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHigh)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Card", style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                        Text("Secondary text", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        LinearProgressIndicator(progress = { 0.6f }, modifier = Modifier.fillMaxWidth())
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SheenButton(onClick = {}, dark = dark, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text("Button") }
                    StyledSwitch(checked = true, onCheckedChange = null)
                }
                StyledSlider(value = 0.4f, onValueChange = {})
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(scheme.primary, scheme.secondary, scheme.tertiary, scheme.surfaceContainerHighest).forEach {
                        Box(Modifier.size(width = 26.dp, height = 18.dp).clip(MaterialTheme.shapes.extraSmall).background(it))
                    }
                }
            }
        }
    }
}
