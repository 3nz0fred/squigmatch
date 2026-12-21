package app.squigmatch.shared.match.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.rounded.Close
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.curveHeading
import app.squigmatch.shared.match.filterCurves
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * "Use a target curve instead of a target IEM": one button that names the current curve, and a sheet with the
 * list (starred first, then the standard targets, then reviewers' own), searchable by any words of its name.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetCurvePicker(vm: MatchViewModel, engine: EngineState, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val t = LocalSmTokens.current
    val current = engine.settings.targetCurve
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SmButton(
            if (current != null) "\u25ce ${current.name}  \u00b7  ${current.reviewer} | ${current.rig}" else "Target curve (instead of a target ${engine.noun})",
            { open = true; vm.loadCurveList() },
            modifier = Modifier.fillMaxWidth(),
        )
        SmText(
            "Standard references (Harman, diffuse field, Etymotic\u2026) and reviewers' own preference curves, from the squig.link sites.",
            color = t.tx2, size = LocalSmDensity.current.small, maxLines = 3,
        )
    }
    if (open) {
        TargetCurveDialog(vm, onDismiss = { open = false })
    }
}

/** Opens the target curve picker as a centred dialog on desktop or a bottom sheet on phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetCurveDialog(vm: MatchViewModel, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    if (matchLayoutFor() == MatchLayout.Wide) {
        // desktop: a centred panel over the window (Escape or a click outside closes it), not the phone's bottom sheet
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        Dialog(onDismissRequest = onDismiss) {
            LaunchedEffect(Unit) { focus.requestFocus() }
            SmPane(
                Modifier.widthIn(max = 620.dp).fillMaxWidth().heightIn(max = 640.dp)
                    .focusRequester(focus).focusTarget()
                    .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
                contentPadding = 16.dp, spacing = 10.dp,
            ) {
                SmStepHeader(
                    "Target curves",
                    trailing = { SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close the target curves") },
                )
                TargetCurveList(vm.targetCurves, vm.curvesLoading, onRetry = { vm.loadCurveList(force = true) }, onPick = { vm.pickCurve(it); onDismiss() }, horizontalPadding = 0.dp)
            }
        }
    } else {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(containerColor = t.s1, contentColor = t.tx, onDismissRequest = onDismiss, sheetState = sheet) {
            TargetCurveList(vm.targetCurves, vm.curvesLoading, onRetry = { vm.loadCurveList(force = true) }, onPick = { vm.pickCurve(it); onDismiss() })
        }
    }
}

/** The searchable list of target curves under their headings. [loading] shows the spinner; an empty list that is not loading says it is offline. */
@Composable
fun TargetCurveList(all: List<CurveEntry>, loading: Boolean, onRetry: () -> Unit, onPick: (CurveEntry) -> Unit, horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = horizontalPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SmSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = "Search target curves")
        SmText("Harman, Super 22, Bad Guy\u2026", color = t.tx2, size = d.small)
        when {
            loading -> Row(
                Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(Modifier.size(32.dp), color = t.acText, strokeWidth = 3.dp)
                SmText("Loading target curves\u2026")
            }
            all.isEmpty() -> Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmText("No target curves are available (offline?). Try again when you are online.", maxLines = 3)
                SmButton("Try again", onRetry)
            }
            else -> {
                val shown = filterCurves(all, query)
                if (shown.isEmpty()) {
                    SmText("No target curve matches \u201c$query\u201d.", Modifier.padding(vertical = 16.dp), maxLines = 3)
                }
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    var heading = ""
                    shown.forEach { c ->
                        val h = curveHeading(c)
                        if (h != heading) {
                            heading = h
                            item(key = "h-$h") {
                                SmText(h, Modifier.padding(top = 12.dp, bottom = 4.dp), color = t.acText, size = d.small, weight = FontWeight.SemiBold)
                            }
                        }
                        item(key = "c-${c.id}") {
                            Row(
                                Modifier.fillMaxWidth().defaultMinSize(minHeight = d.target).clickable(role = Role.Button) { onPick(c) }.padding(vertical = 6.dp),
                                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    SmText(c.name, maxLines = 2)
                                    SmText(c.reviewer + (if (c.sources > 1) " +${c.sources - 1}" else "") + " | " + c.rig, color = t.tx2, size = d.small, maxLines = 2)
                                }
                                if (c.starred) Icon(Icons.Rounded.Star, "Starred", tint = t.warn)
                            }
                        }
                    }
                }
            }
        }
    }
}
