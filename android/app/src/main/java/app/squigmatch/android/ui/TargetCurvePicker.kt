package app.squigmatch.android.ui

import app.squigmatch.shared.match.curveHeading
import app.squigmatch.shared.match.filterCurves

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.UiState
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge

/**
 * "Use a target curve instead of a target IEM": one button that names the current curve, and a sheet with the
 * list (starred first, then the standard targets, then reviewers' own), searchable by any words of its name.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TargetCurvePicker(state: UiState, engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val current = engine.settings.targetCurve
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SmButton(
            if (current != null) "◎ ${current.name}  ·  ${current.reviewer} | ${current.rig}" else "Target curve (instead of a target ${engine.noun})",
            { open = true; vm.loadTargetCurves() },
            modifier = Modifier.fillMaxWidth(),
        )
        SmText(
            "Standard references (Harman, diffuse field, Etymotic…) and reviewers' own preference curves, from the squig.link sites.",
            color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small, maxLines = 3,
        )
    }
    if (open) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            containerColor = glassTint(BottomSheetDefaults.ContainerColor),
            contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
            onDismissRequest = { open = false }, sheetState = sheet) {
            CurveList(state.targetCurves, state.curvesLoading, onRetry = { vm.loadTargetCurves(force = true) }, onPick = { vm.pickCurve(it); open = false })
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CurveList(all: List<CurveEntry>?, loading: Boolean, onRetry: () -> Unit, onPick: (CurveEntry) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            label = { Text("Search target curves") },
            placeholder = { Text("Harman, Super 22, Bad Guy…") },
            shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = query.isNotEmpty()),
        )
        when {
            loading || all == null -> Row(
                Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LoadingIndicator(Modifier.size(36.dp))
                Text("Loading target curves…", style = MaterialTheme.typography.bodyMedium)
            }
            all.isEmpty() -> Column(Modifier.padding(vertical = 16.dp)) {
                Text(
                    "No target curves are available (offline?). Try again when you are online.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = onRetry) { Text("Try again") }
            }
            else -> {
                val shown = filterCurves(all, query)
                if (shown.isEmpty()) {
                    Text("No target curve matches “$query”.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp))
                }
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    var heading = ""
                    shown.forEach { c ->
                        val h = curveHeading(c)
                        if (h != heading) {
                            heading = h
                            item(key = "h-$h") {
                                Text(
                                    h, style = MaterialTheme.typography.labelLarge, color = glassSafeTextColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                                )
                            }
                        }
                        item(key = "c-${c.id}") {
                            ListItem(
                                headlineContent = { Text(c.name) },
                                supportingContent = {
                                    Text(c.reviewer + (if (c.sources > 1) " +${c.sources - 1}" else "") + " | " + c.rig)
                                },
                                trailingContent = {
                                    if (c.starred) Icon(Icons.Rounded.Star, "Starred", tint = MaterialTheme.colorScheme.tertiary)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable { onPick(c) },
                            )
                        }
                    }
                }
            }
        }
    }
}
