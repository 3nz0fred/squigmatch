package app.squigmatch.shared.match.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.SavedItem
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmStepBadge
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.delay

/**
 * One side of the pick card: pick what you have (source) or what you want (target). The two sides sit in one pane with the
 * swap button between them (Reference design 2, phone). [step] is the badge number, [dot] the side's curve colour.
 * Search, stacking, importing and browsing all go through [vm]; the file picker and the question about an imported file
 * are the view model's (the screen only shows [MatchViewModel.pendingImport]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SideBlock(
    side: Side, step: Int, vm: MatchViewModel, engine: EngineState, dot: Color, modifier: Modifier = Modifier,
    onCompare: ((Side) -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val key = side.key
    val s = engine.side(key)
    val noun = engine.noun
    val title = if (side == Side.Source) "Source: what you have" else "Target: what you want"
    val hits = vm.hits(side)
    val query = vm.query(side)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val stacking = side in vm.stackArmed

    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            SmStepBadge(step)
            SmText(title, color = t.tx2, size = d.small, weight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
            Box(Modifier.size(10.dp).background(dot, CircleShape))   // the curve's colour in the chart
        }
        AnimatedVisibility(visible = side in vm.loading) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3) }
        SmText(
            s.describe.ifBlank { if (side == Side.Source) "No $noun yet" else "No target $noun yet" },
            size = 17.sp, weight = FontWeight.SemiBold, maxLines = 3,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (s.loaded && s.rig.isNotBlank()) SmChip("Rig ${s.rig}")
            if (s.loaded && s.reviewers > 0) SmChip(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers")
            SmChip(
                "Favourite", icon = if (s.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder, selected = s.favourite,
                enabled = s.loaded, onClick = { vm.toggleFavourite(side) },
            )
            SmChip("Mine", icon = Icons.Rounded.Check, selected = s.mine, enabled = s.loaded, onClick = { vm.toggleMine(side) })
        }

        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            SmSearchField(
                query, { vm.onQuery(side, it) }, Modifier.weight(1f), enabled = vm.indexReady,
                label = if (vm.indexReady) "Search $noun or brand" else "Waiting for the index\u2026",
            )
            if (query.isNotEmpty()) {
                SmButton(null, { vm.onQuery(side, ""); vm.clearHits(side) }, icon = Icons.Rounded.Clear, contentDescription = "Clear search")
            }
        }
        AnimatedVisibility(visible = side in vm.searching) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3) }
        // Results appear under the field: scroll them into view, above the keyboard.
        val results = remember { BringIntoViewRequester() }
        LaunchedEffect(hits) {
            if (hits.isNotEmpty()) {
                delay(150)  // let the list lay out first
                results.bringIntoView()
            }
        }
        AnimatedVisibility(visible = hits.isNotEmpty()) {
            val shape = RoundedCornerShape(d.radius)
            Column(
                Modifier.bringIntoViewRequester(results).heightIn(max = 320.dp).background(t.s2, shape).border(1.dp, t.line2, shape)
                    .verticalScroll(rememberScrollState()),
            ) {
                hits.forEach { hit ->
                    HitRow(hit) {
                        vm.pick(side, hit)
                        keyboard?.hide()
                        focus.clearFocus()
                    }
                }
            }
        }

        // Browse library / Import file / + Stack / Stack all (the PC app's buttons of the same names)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Browse\u2026", { vm.openBrowse(side) }, enabled = vm.indexReady, icon = Icons.Rounded.FolderOpen)
            SmButton("Import file\u2026", { vm.importFile(side) }, icon = Icons.Rounded.FileOpen)
            if (stacking) SmButton("Cancel + Stack", { vm.toggleStackMode(side) }, kind = SmButtonKind.Tonal)
            else SmButton("+ Stack", { vm.toggleStackMode(side) }, enabled = vm.indexReady)
            SmButton("Stack all", { vm.stackAll(side) }, enabled = s.variants.isNotEmpty())
            // Compare hand-off: adds this side to the Compare tab and opens it (the app does both on the view model's event).
            if (onCompare != null) SmButton("Compare", { onCompare(side) }, enabled = s.loaded)
        }
        AnimatedVisibility(visible = stacking) {
            SmText(
                "Search or browse, then pick a measurement to add to the $key's average.",
                color = t.acText, size = d.small, maxLines = 3,
            )
        }

        // The target is either an IEM / headphone (above) or a target curve (the picker): one or the other.
        if (side == Side.Target) {
            SmText("Or use a target curve", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
            TargetCurvePicker(vm, engine)
        }

        // The members of the average: one row each with a remove button, and Clear stack.
        AnimatedVisibility(visible = s.stack.size > 1) {
            Column(Modifier, Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmText("In the average (${s.stack.size}, median)", Modifier.weight(1f), color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                    SmButton("Clear stack", { vm.stackClear(side) })
                }
                val shape = RoundedCornerShape(d.radius)
                Column(Modifier.heightIn(max = 200.dp).background(t.s2, shape).border(1.dp, t.line2, shape).verticalScroll(rememberScrollState())) {
                    s.stack.forEach { m ->
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                SmText(m.title(), maxLines = 2)
                                if (m.rig.isNotBlank()) SmText(if (m.local) "Local file \u00b7 ${m.rig}" else "Rig ${m.rig}", color = t.tx2, size = d.small)
                            }
                            SmButton(null, { vm.stackRemove(side, m.index) }, icon = Icons.Rounded.Close, contentDescription = "Remove ${m.title()} from the average")
                        }
                    }
                }
            }
        }

        if (engine.saved.isNotEmpty()) {
            SmDropdown(
                value = "", options = engine.saved, optionLabel = { it.label }, label = "My ${engine.nounPlural} & Favourites",
                onSelect = { item: SavedItem ->
                    vm.loadSaved(side, item)
                    focus.clearFocus()
                },
                leading = { item -> Icon(if (item.list == "owned") Icons.Rounded.Check else Icons.Rounded.Star, null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AnimatedVisibility(visible = s.variants.size > 1) {
            SmDropdown(
                value = s.variants.getOrNull(s.variant) ?: "", options = s.variants.indices.toList(),
                optionLabel = { s.variants.getOrElse(it) { "" } }, label = "Variant",
                onSelect = { vm.setVariant(side, it) }, modifier = Modifier.fillMaxWidth(),
            )
        }

        SmSwitchRow(
            "Every reviewer (median)", s.every, { vm.setEvery(side, it) },
            hint = "Combine the measurements from all reviewers.", enabled = s.loaded,
        )
    }
}

@Composable
private fun HitRow(hit: SearchHit, onClick: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = d.target).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.Center,
    ) {
        SmText(hit.label, maxLines = 2)
        if (hit.variants.size > 1) SmText("${hit.variants.size} variants", color = t.tx2, size = d.small)
    }
}
