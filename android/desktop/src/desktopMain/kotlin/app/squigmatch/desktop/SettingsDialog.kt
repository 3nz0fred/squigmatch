package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode

private fun parseSeedColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val value = clean.toLongOrNull(16) ?: return Color(0xFF0B79C4)
    return if (clean.length <= 6) Color(0xFF000000L or value) else Color(value)
}

/**
 * Desktop Settings & Appearance dialog: live Theme Gallery, Mode (Dark/Black/Light), Material (Flat/Glass),
 * start-up defaults, Equalizer APO output info, and A/B Listen source settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopSettingsDialog(
    appearance: Appearance,
    onAppearanceChange: (Appearance) -> Unit,
    defaults: Defaults,
    onDefaultsChange: (Defaults) -> Unit,
    abSource: String,
    abLoudnessMatch: Boolean,
    onAbSourceChange: (String) -> Unit,
    onAbLoudnessChange: (Boolean) -> Unit,
    apoStatusText: String,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val presets: List<ThemeSpec> = remember {
        runCatching { ThemeSpecs.presets(readBundledText("themes.json")) }.getOrDefault(emptyList())
    }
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
                        presets.forEach { spec ->
                            val selected = spec.id == appearance.spec.id
                            val swatch = parseSeedColor(spec.seed)
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) t.acs else t.s2)
                                    .border(1.dp, if (selected) t.ac else t.line2, RoundedCornerShape(10.dp))
                                    .clickable { onAppearanceChange(appearance.copy(spec = spec)) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(Modifier.size(14.dp).background(swatch, CircleShape).border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape))
                                SmText(spec.name, color = if (selected) t.onAcs else t.tx, size = 12.sp, weight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                            }
                        }
                    }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))

                // Start-up defaults
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmText("Start-up defaults", size = 13.5.sp, weight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SmText("Default tab", color = t.tx2, size = 12.5.sp)
                        SmSegmented(
                            options = listOf("IEMs", "Headphones"),
                            selected = if (defaults.tab == "headphone") 1 else 0,
                            onSelect = { onDefaultsChange(defaults.copy(tab = if (it == 1) "headphone" else "iem")) },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SmText("Default band count", color = t.tx2, size = 12.5.sp)
                        val bandChoices = listOf(5, 8, 10, 15, 20)
                        val selIdx = bandChoices.indexOf(defaults.bands ?: 10).takeIf { it >= 0 } ?: 2
                        SmSegmented(
                            options = bandChoices.map { it.toString() },
                            selected = selIdx,
                            onSelect = { onDefaultsChange(defaults.copy(bands = bandChoices[it])) },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SmText("Smoothing on by default", color = t.tx2, size = 12.5.sp)
                        SmSwitch(checked = defaults.smooth ?: true, onCheckedChange = { onDefaultsChange(defaults.copy(smooth = it)) }, contentDescription = "Smoothing on by default")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SmText("Use shelves when available", color = t.tx2, size = 12.5.sp)
                        SmSwitch(checked = defaults.shelves ?: true, onCheckedChange = { onDefaultsChange(defaults.copy(shelves = it)) }, contentDescription = "Use shelves when available")
                    }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))

                // A/B Listen
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmText("A/B Listen preview", size = 13.5.sp, weight = FontWeight.SemiBold)
                    SmText("Test signal", color = t.tx2, size = 11.5.sp)
                    SmSegmented(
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

                // Equalizer APO
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmText("Equalizer APO", size = 13.5.sp, weight = FontWeight.SemiBold)
                    SmText(apoStatusText, color = t.tx2, size = 12.sp, maxLines = 3)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmButton("Done", onDismiss, kind = SmButtonKind.Primary)
            }
            }
        }
    }
}
