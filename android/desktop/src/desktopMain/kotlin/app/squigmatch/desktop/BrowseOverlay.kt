package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.browse.BrowseScope
import app.squigmatch.shared.browse.browseRigs
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The library browser: every IEM of the index with filters, over the window. A row loads onto the side it was opened for, or adds to its stack. Escape closes it. */
@Composable
fun BrowseOverlay(m: MatchViewModel) {
    val t = LocalSmTokens.current
    val side = m.browsing ?: return
    val f = m.browseFilters
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(remember { MutableInteractionSource() }, null) { m.closeBrowse() }
            .focusRequester(focus).focusTarget()
            .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { m.closeBrowse(); true } else false },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 880.dp).fillMaxWidth(0.8f).height(620.dp).shadow(24.dp, shape).background(t.s1, shape).border(1.dp, t.line2, shape)
                .clickable(remember { MutableInteractionSource() }, null) {}.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmStepHeader(
                "Browse the library for the ${if (side == Side.Source) "source" else "target"}", step = if (side == Side.Source) 1 else 2,
                trailing = { SmButton(null, { m.closeBrowse() }, icon = Icons.Rounded.Close, tooltip = "Close", contentDescription = "Close the browser") },
            )
            Box(Modifier.fillMaxWidth()) {
                SmField(f.text, { m.updateBrowseFilters(f.copy(text = it)) }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start)
                if (f.text.isEmpty()) SmText("Filter by model, brand or reviewer\u2026", Modifier.padding(start = 11.dp).align(Alignment.CenterStart), color = t.tx2)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                SmSegmented(listOf("All", "Mine", "Favourites"), BrowseScope.ALL_SCOPES.indexOf(f.scope).coerceAtLeast(0), { m.updateBrowseFilters(f.copy(scope = BrowseScope.ALL_SCOPES[it])) })
                val rigs = browseRigs("iem")
                SmSegmented(listOf("Any rig") + rigs.map { "$it rig" }, if (f.rig.isBlank()) 0 else rigs.indexOf(f.rig) + 1, { m.updateBrowseFilters(f.copy(rig = if (it == 0) "" else rigs[it - 1])) })
                SmSwitchRow("Variants only", f.variantsOnly, { m.updateBrowseFilters(f.copy(variantsOnly = it)) }, Modifier.weight(1f))
                SmButton("Clear", { m.updateBrowseFilters(f.cleared()) }, enabled = f.activeCount > 0)
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(t.s2, RoundedCornerShape(10.dp)).padding(4.dp)) {
                val rows = m.browseResult.rows
                if (rows.isEmpty()) SmText(if (m.browseBusy) "Loading\u2026" else m.browseResult.countText(), Modifier.align(Alignment.Center), color = t.tx2, size = 13.sp)
                else LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(rows, key = { i, r -> "${r.id}/${r.variant}/${r.savedId}/$i" }) { _, r -> BrowseRowView(r, side, m) }
                }
            }
            SmText(m.browseResult.countText(), color = t.tx2, size = 12.sp)
        }
    }
}

@Composable
private fun BrowseRowView(r: BrowseRow, side: Side, m: MatchViewModel) {
    val t = LocalSmTokens.current
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(7.dp)).background(if (hover) t.s3 else Color.Transparent)
            .hoverable(src).clickable { m.pickRow(r, stack = false) }.padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SmText(r.model.ifBlank { r.label }, Modifier.weight(1f), weight = if (r.whole) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal)
        SmText(r.brand, Modifier.width(120.dp), color = t.tx2, size = 11.5.sp)
        SmText(
            if (r.whole) "${r.variants} variants" else listOf(r.reviewer, r.rig, r.variantLabel).filter { it.isNotBlank() }.joinToString(" \u00B7 "),
            Modifier.width(200.dp), color = t.tx2, size = 11.5.sp,
        )
        if (!r.isSaved) SmButton("Stack", { m.pickRow(r, stack = true) }, icon = Icons.Rounded.Add, tooltip = "Add to the ${side.key}'s stack", enabled = m.state?.side(side.key)?.loaded == true)
    }
}
