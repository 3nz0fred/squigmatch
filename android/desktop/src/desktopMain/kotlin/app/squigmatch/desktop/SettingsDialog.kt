package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.ThemeState
import app.squigmatch.shared.ui.theme.ThemeStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode

private fun parseSeedColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val value = clean.toLongOrNull(16) ?: return Color(0xFF0B79C4)
    return if (clean.length <= 6) Color(0xFF000000L or value) else Color(value)
}

/** What the settings window can do with the user's own themes. */
class ThemeActions(
    val new: () -> Unit,
    val edit: () -> Unit,
    val duplicate: () -> Unit,
    val delete: (name: String) -> Unit,
)

/**
 * Desktop Settings & Appearance dialog: live Theme Gallery, Mode (Dark/Black/Light), Material (Flat/Glass),
 * start-up defaults, profiles, Equalizer APO output info, and A/B Listen source settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopSettingsDialog(
    appearance: Appearance,
    onAppearanceChange: (Appearance) -> Unit,
    abSource: String,
    abLoudnessMatch: Boolean,
    onAbSourceChange: (String) -> Unit,
    onAbLoudnessChange: (Boolean) -> Unit,
    /** Start-up defaults and profiles (StartupDefaultsSection, ProfilesSection). */
    startup: List<@Composable () -> Unit> = emptyList(),
    /** The Equalizer APO part (ApoOutputsSection). */
    apoSection: @Composable () -> Unit = {},
    onDismiss: () -> Unit,
    /** Picks a theme of the gallery. */
    onThemeChosen: (ThemeSpec) -> Unit,
    /** The presets and the user's themes; null shows the presets only, with nothing to edit them with. */
    themes: ThemeState? = null,
    themeId: String = appearance.spec.storedId,
    /** A theme that couldn't be found, or a themes file that couldn't be read. */
    themeNotice: String? = null,
    themeActions: ThemeActions? = null,
    /** About and updates, the last section. */
    about: (@Composable () -> Unit)? = null,
    backupHome: java.io.File? = null,
) {
    val t = LocalSmTokens.current
    val bundled: List<ThemeSpec> = remember {
        runCatching { ThemeSpecs.presets(readBundledText("themes.json")) }.getOrDefault(emptyList())
    }
    val gallery = themes?.gallery ?: bundled
    val selectedSpec = gallery.firstOrNull { it.storedId == themeId }
    var deleting by remember { mutableStateOf<String?>(null) }
    val modes = listOf(SmMode.Dark, SmMode.Black, SmMode.Light)
    val materials = listOf(SmMaterial.Flat, SmMaterial.Glass)
    val sources = listOf(
        "pink_noise" to "Pink noise",
        "bass_transient" to "Bass transient",
        "harmonic_pad" to "Harmonic pad",
        "sine_sweep" to "Sine sweep",
    )

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().heightIn(max = 760.dp),
                contentPadding = 20.dp,
                spacing = 14.dp,
                opaque = true,
            ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SmText("Settings & Appearance", size = 18.sp, weight = FontWeight.SemiBold)
                    SmText("Theme changes apply live across every tab.", color = t.tx2, size = 12.sp)
                }
                SmButton(null, onDismiss, icon = Icons.Rounded.Close, tooltip = "Close settings", contentDescription = "Close settings")
            }

            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Appearance section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmText("Appearance", size = 13.5.sp, weight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SmText("Mode", color = t.tx2, size = 11.5.sp)
                            SmSegmented(
                                options = listOf("Dark", "Black", "Light"),
                                selected = modes.indexOf(appearance.mode).coerceAtLeast(0),
                                onSelect = { onAppearanceChange(appearance.copy(mode = modes[it])) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SmText("Material", color = t.tx2, size = 11.5.sp)
                            SmSegmented(
                                options = listOf("Flat", "Glass"),
                                selected = materials.indexOf(appearance.material).coerceAtLeast(0),
                                onSelect = { onAppearanceChange(appearance.copy(material = materials[it])) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    SmText("Colour theme", color = t.tx2, size = 11.5.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        gallery.forEach { spec ->
                            val selected = spec.storedId == themeId
                            val swatch = parseSeedColor(spec.seed)
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) t.acs else t.s2)
                                    .border(1.dp, if (selected) t.acText else t.line2, RoundedCornerShape(10.dp))
                                    .selectable(selected, role = Role.RadioButton) { onThemeChosen(spec) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(Modifier.size(14.dp).background(swatch, CircleShape).border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape))
                                SmText(spec.name, color = if (selected) t.onAcs else t.tx, size = 12.sp, weight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                            }
                        }
                    }
                    themeActions?.let { actions ->
                        val full = (themes?.custom?.size ?: 0) >= ThemeStore.MAX_THEMES
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmButton("New theme…", actions.new, icon = Icons.Rounded.Add)
                            SmButton("Edit…", actions.edit, tooltip = "Change the colours of the selected theme", contentDescription = "Edit…")
                            SmButton("Duplicate", actions.duplicate, tooltip = "Keep a copy of the selected theme as your own", contentDescription = "Duplicate", enabled = !full)
                            val own = selectedSpec?.takeIf { it.storedId.startsWith(CUSTOM_PREFIX) }
                            SmButton("Delete", { deleting = own?.name }, enabled = own != null)
                        }
                    }
                    if (themeActions != null && (themes?.custom?.size ?: 0) >= ThemeStore.MAX_THEMES) {
                        SmText("That is the most themes SquigMatch keeps. Delete one first.", color = t.tx2, size = 12.sp, maxLines = 2)
                    }
                    themeNotice?.let { SmText(it, color = t.bad, size = 12.sp, maxLines = 5) }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))

                backupHome?.let {
                    BackupSection(it)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                }
                startup.forEach { it(); Box(Modifier.fillMaxWidth().height(1.dp).background(t.line)) }

                // A/B Listen
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmText("A/B Listen preview", size = 13.5.sp, weight = FontWeight.SemiBold)
                    SmText("Test signal", color = t.tx2, size = 11.5.sp)
                    if (app.squigmatch.shared.listen.LocalSignalChoice.current != null) app.squigmatch.shared.listen.SignalPicker()
                    else SmSegmented(
                        options = sources.map { it.second },
                        selected = sources.indexOfFirst { it.first == abSource }.coerceAtLeast(0),
                        onSelect = { onAbSourceChange(sources[it].first) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SmText("Loudness-match Original & EQ", color = t.tx2, size = 12.5.sp)
                        SmSwitch(checked = abLoudnessMatch, onCheckedChange = onAbLoudnessChange, contentDescription = "Loudness-match Original and EQ")
                    }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))

                apoSection()
                backupHome?.let { home ->
                    var failed by remember { mutableStateOf(false) }
                    SmButton("Open log folder", {
                        failed = runCatching { java.awt.Desktop.getDesktop().open(home) }.isFailure
                    })
                    if (failed) SmText("Could not open the data folder.", color = t.bad)
                }
                about?.let { Box(Modifier.fillMaxWidth().height(1.dp).background(t.line)); it() }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmButton("Done", onDismiss, kind = SmButtonKind.Primary)
            }
            }
        }
    }

    deleting?.let { name ->
        Dialog(onDismissRequest = { deleting = null }) {
            CompositionLocalProvider(LocalSmInDialog provides true) {
                SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                    SmText("Delete the theme $name? This can't be undone.", maxLines = 4)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        SmButton("Cancel", { deleting = null })
                        SmButton("Delete theme", { themeActions?.delete?.invoke(name); deleting = null }, kind = SmButtonKind.Primary)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BackupSection(home: java.io.File) {
    var expanded by remember(home) { mutableStateOf(false) }
    var selected by remember(home) { mutableStateOf<java.io.File?>(null) }
    var pending by remember(home) { mutableStateOf(pendingRestore(home)) }
    var error by remember(home) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmText("Data backups", weight = FontWeight.SemiBold)
        if (pending) {
            SmText("Close and reopen SquigMatch to restore your backup.", maxLines = 2)
            SmButton("Cancel restore", {
                runCatching { cancelRestore(home) }
                    .onSuccess { pending = false; error = null }
                    .onFailure { error = "Could not cancel. Check access to the data folder." }
            })
        } else {
            SmButton(if (expanded) "Hide backups" else "Restore backup…", {
                expanded = !expanded
                selected = null
                error = null
            })
            if (expanded) {
                val choices = remember(home) { runCatching { restoreChoices(home) }.getOrNull() }
                if (choices == null) SmText("Could not read backups.")
                else if (choices.isEmpty()) SmText("No backups yet. A copy is saved when the app version changes.", maxLines = 2)
                else choices.forEach { file ->
                    val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(file.lastModified()))
                    SmButton("${file.name}  ·  $date", { selected = file; error = null })
                }
                selected?.let { source ->
                    SmText("Restore ${source.name} on next launch? Matching files will be replaced. A copy of your current data will be saved first. Device EQ is untouched.", maxLines = 5)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmButton("Restore on next launch", {
                            runCatching { queueRestore(home, source) }
                                .onSuccess { pending = true; expanded = false; selected = null; error = null }
                                .onFailure { error = "Could not prepare this backup. Check its files and available disk space." }
                        })
                        SmButton("Cancel", { selected = null; error = null })
                    }
                }
            }
        }
        error?.let { SmText(it, color = LocalSmTokens.current.tx2, maxLines = 3) }
    }
}
