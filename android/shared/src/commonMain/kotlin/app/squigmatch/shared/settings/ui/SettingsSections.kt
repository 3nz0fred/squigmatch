package app.squigmatch.shared.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.FitRanges
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.deviceLabel
import app.squigmatch.shared.match.deviceName
import app.squigmatch.shared.match.deviceOptions
import app.squigmatch.shared.match.profileSummary
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.EngineStart
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmBandPicker
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private val FallbackPresets = listOf(5, 8, 10, 15, 20, 30, 50, 100)
private val Tabs = listOf("iem" to "IEMs", "headphone" to "Headphones")
/** The device choice for "no default": the connected device when there is one, else the list's first. */
const val FIRST_DEVICE = "First in the list"

@Composable
private fun Heading(text: String) =
    SmText(text, size = if (LocalSmDensity.current.target < 48.dp) 13.5.sp else 17.sp, weight = FontWeight.SemiBold)

/** What the app starts with. A default the user never set shows the value the engine starts with. */
@Composable
fun StartupDefaultsSection(defaults: Defaults, engine: EngineState?, vm: MatchViewModel) {
    val bands = defaults.bands ?: EngineStart.BANDS
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Start-up defaults")
        SmLabelled("Open tab") {
            SmSegmented(
                options = Tabs.map { it.second },
                selected = Tabs.indexOfFirst { it.first == defaults.tab }.coerceAtLeast(0),
                onSelect = { vm.setDefaultTab(Tabs[it].first) },
                modifier = Modifier.fillMaxWidth(),
                equalWidth = true,
            )
        }
        SmRangeField(
            value = bands.toDouble(),
            range = FitRanges.MIN_BANDS.toDouble()..FitRanges.MAX_BANDS.toDouble(),
            onCommit = { vm.setDefaultBands(it.toInt()) },
            label = "Bands",
            decimals = 0,
            modifier = Modifier.width(120.dp),
        )
        SmBandPicker(options = engine?.presets ?: FallbackPresets, selected = bands, onSelect = vm::setDefaultBands)
        SmDropdown(
            label = "Device",
            value = defaults.device?.takeIf { it.isNotBlank() }?.let { deviceLabel(it, engine?.connected) } ?: FIRST_DEVICE,
            options = listOf<String?>(null) + deviceOptions(engine?.devices.orEmpty(), engine?.connected),
            optionLabel = { it ?: FIRST_DEVICE },
            onSelect = { vm.setDefaultDevice(it?.let(::deviceName)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = engine != null,
        )
        SmSwitchRow("Max out", defaults.maxOut ?: EngineStart.MAX_OUT, vm::setDefaultMaxOut, hint = "Follow the target as closely as the device allows.")
        SmSwitchRow("Shelf filters", defaults.shelves ?: EngineStart.SHELVES, vm::setDefaultShelves, hint = "Use low and high shelves where they help.")
        SmSwitchRow("Smooth first", defaults.smooth ?: EngineStart.SMOOTH, vm::setDefaultSmooth, hint = "Fit a smoothed difference: 1/24 octave, widening to 1/3 octave above 5 kHz.")
        SmSwitchRow("Add preferences as filters", defaults.layer ?: EngineStart.LAYER, vm::setDefaultLayer, hint = "Keep preferences as their own filters instead of blending them into the fit.")
        SmText("Used when the app starts. A connected device is chosen before the default one.", color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small, maxLines = 2)
    }
}

/** What a [ProfilesSection] button asks before it does anything; [ProfileDialog] shows it. */
sealed interface ProfileAsk {
    data object Save : ProfileAsk
    data class Rename(val profile: Profile) : ProfileAsk
    data class Delete(val profile: Profile) : ProfileAsk
}

/**
 * The saved profiles, for a settings screen and the Match page's Profiles window. [said]: the last message, for a window that
 * covers the place messages usually show. [titled]: false where the window's own title already says it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesSection(
    profiles: List<Profile>, vm: MatchViewModel, onAsk: (ProfileAsk) -> Unit, said: String? = null,
    titled: Boolean = true, onLoaded: () -> Unit = {},
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val ready = vm.state != null
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            if (titled) Heading("Profiles")
            SmText(
                "Saved fit settings, limits and target preferences. Load and Save use the ${if (vm.kind == "headphone") "Headphones" else "IEMs"} tab.",
                color = t.tx2, size = d.small, maxLines = 3,
            )
        }
        if (profiles.isEmpty()) SmText("No profiles yet.", color = t.tx2, size = d.small)
        profiles.forEach { p ->
            Column(
                Modifier.fillMaxWidth().background(t.s2, RoundedCornerShape(d.radius)).border(1.dp, t.line, RoundedCornerShape(d.radius)).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmText(p.name, weight = FontWeight.SemiBold)
                SmText(profileSummary(p), color = t.tx2, size = d.small, maxLines = 2)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmButton("Load", { vm.loadProfile(p); onLoaded() }, kind = SmButtonKind.Tonal, enabled = ready && !vm.fitting, horizontalPadding = 10.dp, contentDescription = "Load ${p.name}")
                    SmButton("Rename", { onAsk(ProfileAsk.Rename(p)) }, horizontalPadding = 10.dp, contentDescription = "Rename ${p.name}")
                    SmButton("Delete", { onAsk(ProfileAsk.Delete(p)) }, horizontalPadding = 10.dp, contentDescription = "Delete ${p.name}")
                }
            }
        }
        SmButton("Save current…", { onAsk(ProfileAsk.Save) }, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, icon = Icons.Rounded.Add, enabled = ready)
        said?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 4) }
    }
}

/** The question behind a [ProfilesSection] button. Kept by the screen, so scrolling the section away does not close it. */
@Composable
fun ProfileDialog(ask: ProfileAsk, vm: MatchViewModel, onDone: () -> Unit) = when (ask) {
    ProfileAsk.Save -> NameDialog("Save profile", "", "Save", { vm.saveProfile(it); onDone() }, onDone)
    is ProfileAsk.Rename -> NameDialog("Rename profile", ask.profile.name, "Rename", { vm.renameProfile(ask.profile.id, it); onDone() }, onDone)
    is ProfileAsk.Delete -> SettingsConfirmDialog(
        "Delete \"${ask.profile.name}\"?", "This can't be undone.", "Delete",
        onConfirm = { vm.deleteProfile(ask.profile.id); onDone() }, onDismiss = onDone,
    )
}

/** A yes-or-no question of a settings screen. */
@Composable
fun SettingsConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    dismissLabel: String = "Cancel",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
                SmText(body, color = t.tx2, size = d.small, maxLines = 6)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton(dismissLabel, onDismiss)
                    SmButton(confirmLabel, onConfirm, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val save = { if (name.isNotBlank()) onConfirm(name.trim()) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 12.dp, opaque = true) {
                SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Name") {
                    SmField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Name",
                        onEnter = save,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton(confirm, save, kind = SmButtonKind.Primary, enabled = name.isNotBlank())
                }
            }
        }
    }
}
