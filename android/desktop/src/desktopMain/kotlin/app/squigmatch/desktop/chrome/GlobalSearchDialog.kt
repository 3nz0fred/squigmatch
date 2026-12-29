package app.squigmatch.desktop.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private data class QuickAction(val label: String, val detail: String, val enabled: Boolean = true, val run: () -> Unit)

/**
 * The desktop quick-search / command palette (Ctrl+K or clicking the title-bar search box).
 * Searches curves for Source or Target via the active [vm] and exposes quick Match actions.
 */
@Composable
fun GlobalSearchDialog(
    vm: MatchViewModel,
    kind: String,
    onKind: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var sideIdx by remember { mutableStateOf(0) } // 0 = Source, 1 = Target
    val targetSide = if (sideIdx == 0) Side.Source else Side.Target
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val hits = if (query.isBlank()) emptyList() else vm.hits(targetSide)
    val noun = vm.state?.noun ?: if (kind == "headphone") "headphone" else "IEM"

    val actions = remember(vm, kind, targetSide, query, noun, vm.canFit, vm.fitting, vm.indexReady, vm.canReindex) {
        listOf(
            QuickAction("Fit EQ", "Run the EQ fit for the current source and target", enabled = vm.canFit) { vm.fitEq(); onDismiss() },
            QuickAction("Swap source and target", "Exchange Source and Target", enabled = !vm.fitting) { vm.swap(); onDismiss() },
            QuickAction("Browse library…", "Open the full ${noun} browser for ${targetSide.key}", enabled = vm.indexReady) { vm.openBrowse(targetSide); onDismiss() },
            QuickAction(
                if (kind == "headphone") "Switch to IEMs" else "Switch to Headphones",
                "Open the other measurement kind tab",
            ) { onKind(if (kind == "headphone") "iem" else "headphone"); onDismiss() },
            QuickAction("Re-index database", "Rebuild the local measurement index", enabled = vm.canReindex) { vm.reindex(); onDismiss() },
        ).filter { a ->
            query.isBlank() || a.label.contains(query, ignoreCase = true) || a.detail.contains(query, ignoreCase = true)
        }
    }

    val pickHit: (SearchHit) -> Unit = { hit ->
        vm.pick(targetSide, hit)
        vm.onQuery(targetSide, "")
        vm.clearHits(targetSide)
        onDismiss()
    }

    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        SmPane(
            Modifier.widthIn(max = 580.dp).fillMaxWidth().heightIn(max = 520.dp)
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false
                },
            contentPadding = 14.dp, spacing = 10.dp,
        ) {
            SmStepHeader(
                "Quick search",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        // which side a picked model goes to; the typed words are searched again for it
                        SmSegmented(listOf("Use as Source", "Use as Target"), sideIdx, {
                            sideIdx = it
                            if (query.isNotBlank()) vm.onQuery(if (it == 0) Side.Source else Side.Target, query)
                        })
                        SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close quick search")
                    }
                },
            )
            SmSearchField(
                query,
                {
                    query = it
                    vm.onQuery(targetSide, it)
                },
                Modifier.fillMaxWidth(),
                enabled = true,
                hint = if (vm.indexReady) "Search ${noun}s or actions…" else "Filter actions…",
                onEnter = {
                    hits.firstOrNull()?.let(pickHit)
                        ?: actions.firstOrNull { it.enabled }?.run?.invoke()
                },
                onEscape = onDismiss,
                focusRequester = focus,
            )
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                if (hits.isNotEmpty()) {
                    SmText("Measurements for ${if (targetSide == Side.Source) "Source" else "Target"}", color = t.acText, size = d.small, weight = FontWeight.SemiBold)
                    val shape = RoundedCornerShape(d.radius)
                    Column(Modifier.fillMaxWidth().background(t.s2, shape).border(1.dp, t.line, shape)) {
                        hits.take(12).forEach { hit ->
                            Column(
                                Modifier.fillMaxWidth().defaultMinSize(minHeight = d.target)
                                    .clickable(role = Role.Button) { pickHit(hit) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                Arrangement.Center,
                            ) {
                                SmText(hit.label, maxLines = 1)
                                if (hit.variants.size > 1) SmText("${hit.variants.size} variants", color = t.tx2, size = d.small)
                            }
                        }
                    }
                }
                if (actions.isNotEmpty()) {
                    SmText("Actions", color = t.tx2, size = d.small, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = if (hits.isNotEmpty()) 6.dp else 0.dp))
                    actions.forEach { a ->
                        Row(
                            Modifier.fillMaxWidth().defaultMinSize(minHeight = d.target)
                                .clickable(enabled = a.enabled, role = Role.Button, onClick = a.run)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                SmText(a.label, color = if (a.enabled) t.tx else t.tx2, weight = FontWeight.Medium)
                                SmText(a.detail, color = t.tx2, size = d.small, maxLines = 1)
                            }
                        }
                    }
                }
                if (hits.isEmpty() && actions.isEmpty()) {
                    SmText("No matches for \u201c$query\u201d.", color = t.tx2, modifier = Modifier.padding(vertical = 8.dp))
                }
            }
        }
    }
}
