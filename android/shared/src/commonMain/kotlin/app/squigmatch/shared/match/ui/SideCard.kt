package app.squigmatch.shared.match.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.focusRequester
import app.squigmatch.shared.ui.components.SmPane
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.MoreVert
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
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepBadge
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.delay

/** Strips trailing " (reviewer, rig)" from a model description so the hero title does not duplicate the chips right under it. */
private val TrailingMeta = Regex("""\s*\([^()]+,\s*[^()]+\)\s*$""")
internal fun heroModelName(describe: String): String = describe.replace(TrailingMeta, "").ifBlank { describe }

/** Who measured what a side holds; null for nothing, or for an average of several. */
internal fun reviewerName(s: app.squigmatch.shared.SideState): String? = when {
    !s.loaded || s.stack.size > 1 -> null
    else -> s.stack.singleOrNull()?.reviewer?.ifBlank { null } ?: TrailingReviewer.find(s.describe)?.groupValues?.get(1)
}
private val TrailingReviewer = Regex("""\(([^()]+),\s*[^()]+\)\s*$""")

/** The chips that say what a side holds: reviewer, rig and how many reviewers (or how many are averaged). */
@Composable
internal fun SideFacts(s: app.squigmatch.shared.SideState, counts: Boolean = true) {
    reviewerName(s)?.let { SmChip(it, icon = Icons.Rounded.Person) }
    if (s.loaded && s.rig.isNotBlank()) SmChip("${s.rig} rig")
    if (s.loaded && s.stack.size > 1) SmChip("${s.stack.size} stacked")
    else if (counts && s.loaded && s.reviewers > 0) SmChip(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers")
}

/** The variants as a segmented box when every name fits in full, else [otherwise]. */
@Composable
internal fun VariantChoice(variants: List<String>, selected: Int, onSelect: (Int) -> Unit, otherwise: @Composable () -> Unit) {
    SubcomposeLayout { c ->
        fun place(slot: String, constraints: Constraints, content: @Composable () -> Unit) =
            subcompose(slot, content).map { it.measure(constraints) }
        // asked how wide it would like to be: only the one that is shown is placed
        val probe = subcompose("probe") { SmSegmented(variants, selected, onSelect, Modifier.clearAndSetSemantics {}) }.first()
        val fits = probe.maxIntrinsicWidth(Constraints.Infinity) <= c.maxWidth
        val free = c.copy(minWidth = 0, minHeight = 0)
        val shown = if (fits) place("box", free) { SmSegmented(variants, selected, onSelect) } else place("otherwise", free, otherwise)
        layout(shown.maxOf { it.width }, shown.maxOf { it.height }) { shown.forEach { it.placeRelative(0, 0) } }
    }
}

/** One chip naming the chosen variant; it opens the list of them all. */
@Composable
internal fun VariantListChip(variants: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SmChip(variants.getOrElse(selected) { "" }, icon = Icons.Rounded.ArrowDropDown, selected = true, onClick = { open = true })
        DropdownMenu(open, { open = false }) {
            variants.forEachIndexed { i, name ->
                DropdownMenuItem(
                    text = { SmText(name, maxLines = 3) },
                    onClick = { open = false; onSelect(i) },
                    leadingIcon = { if (i == selected) Icon(Icons.Rounded.Check, "Chosen", Modifier.size(18.dp)) else Box(Modifier.size(18.dp)) },
                )
            }
        }
    }
}

/** The label of a side's More button: with the size of the average while one is being made. */
internal fun moreLabel(stackSize: Int): String = if (stackSize > 1) "More ($stackSize)" else "More"

/**
 * One side of the pick card: pick what you have (source) or what you want (target). The two sides sit in one pane with the
 * swap button between them (Reference design 2, phone). [step] is the badge number, [dot] the side's curve colour.
 * Search, stacking, importing and browsing all go through [vm]; the file picker and the question about an imported file
 * are the view model's (the screen only shows [MatchViewModel.pendingImport]). The wide layout shows the two halves apart:
 * [SideTop] in the hero band, with [SideMore] behind its More button.
 */
@Composable
fun SideBlock(
    side: Side, step: Int, vm: MatchViewModel, engine: EngineState, dot: Color, modifier: Modifier = Modifier,
    onCompare: ((Side) -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        SideTop(side, step, vm, engine, dot, onCompare)
        SideMore(side, vm, engine)
    }
}

/**
 * What picks a side: the title and curve colour, the name, rig / reviewer / Favourite / Mine, the search with its hits, and
 * Browse / Import file / + Stack / Stack all. With [hero] (the wide layout's band) there is no search field of its own
 * (Browse and the title bar's search pick), Favourite and Import are icons and everything else is behind More.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.SideTop(
    side: Side, step: Int, vm: MatchViewModel, engine: EngineState, dot: Color,
    onCompare: ((Side) -> Unit)? = null, hero: Boolean = false,
    onOpenTargetCurves: (() -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val s = engine.side(side.key)
    val noun = engine.noun
    val title = if (side == Side.Source) "Source: what you have" else "Target: what you want"
    val hits = vm.hits(side)
    val query = vm.query(side)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val stacking = side in vm.stackArmed
    val pickHit: (SearchHit) -> Unit = { hit ->
        vm.pick(side, hit)
        keyboard?.hide()
        focus.clearFocus()
    }
    val clearSearch = { vm.onQuery(side, ""); vm.clearHits(side) }
    val usingCurve = side == Side.Target && engine.settings.targetCurve != null

    Row(
        Modifier.fillMaxWidth().then(if (hero) Modifier.heightIn(min = d.control) else Modifier),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        SmStepBadge(step)
        SmText(title, color = t.tx2, size = d.small, weight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
        if (hero && side == Side.Target && onOpenTargetCurves != null) {
            SmSegmented(
                listOf(if (vm.kind == "headphone") "HP" else "IEM", "Target curve"),
                selected = if (usingCurve) 1 else 0,
                onSelect = { idx -> if (idx == 1) onOpenTargetCurves() },
            )
        }
        if (!hero) Box(Modifier.size(10.dp).background(dot, CircleShape))   // the curve's colour in the chart
    }
    AnimatedVisibility(visible = side in vm.loading) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3) }
    val modelText = s.describe.ifBlank { if (side == Side.Source) "No $noun yet" else "No target $noun yet" }
    if (hero) {
        SmText(heroModelName(modelText), Modifier.heightIn(min = 22.dp), size = 15.5.sp, weight = FontWeight.SemiBold, maxLines = 2)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SideFacts(s)
            SmChip("Mine", icon = Icons.Rounded.Check, selected = s.mine, enabled = s.loaded, onClick = { vm.toggleMine(side) })
            if (s.variants.size in 2..3) VariantChoice(s.variants, s.variant, { vm.setVariant(side, it) }) {
                // the names do not fit in one box: a chip each, wrapping, so every one of them is read in full
                FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp), Arrangement.spacedBy(2.dp)) {
                    s.variants.forEachIndexed { i, name -> SmChip(name, selected = i == s.variant, onClick = { vm.setVariant(side, i) }) }
                }
            }
        }
    } else {
        SmText(modelText, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 3)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (s.loaded && s.rig.isNotBlank()) SmChip("Rig ${s.rig}")
            if (s.loaded && s.reviewers > 0) SmChip(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers")
            SmChip(
                "Favourite", icon = if (s.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder, selected = s.favourite,
                enabled = s.loaded, onClick = { vm.toggleFavourite(side) },
            )
            SmChip("Mine", icon = Icons.Rounded.Check, selected = s.mine, enabled = s.loaded, onClick = { vm.toggleMine(side) })
        }
    }

    if (!hero) {
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            SmSearchField(
                query, { vm.onQuery(side, it) }, Modifier.weight(1f), enabled = vm.indexReady,
                label = if (vm.indexReady) "Search $noun or brand" else "Waiting for the index\u2026",
                onEnter = { hits.firstOrNull()?.let(pickHit) }, onEscape = clearSearch,
            )
            if (query.isNotEmpty()) SmButton(null, clearSearch, icon = Icons.Rounded.Clear, contentDescription = "Clear search")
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
                hits.forEach { hit -> HitRow(hit) { pickHit(hit) } }
            }
        }
    }

    // Browse library / Import file / + Stack / Stack all (the PC app's buttons of the same names)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(if (hero) 6.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(if (hero) 4.dp else 8.dp)) {
        SmButton("Browse\u2026", { vm.openBrowse(side) }, enabled = vm.indexReady, icon = Icons.Rounded.FolderOpen, horizontalPadding = if (hero) 8.dp else 12.dp)
        if (!hero) SmButton("Import file\u2026", { vm.importFile(side) }, icon = Icons.Rounded.FileOpen)
        if (stacking) SmButton("Cancel + Stack", { vm.toggleStackMode(side) }, kind = SmButtonKind.Tonal, horizontalPadding = if (hero) 8.dp else 12.dp)
        else SmButton("+ Stack", { vm.toggleStackMode(side) }, enabled = vm.indexReady, horizontalPadding = if (hero) 8.dp else 12.dp)
        SmButton("Stack all", { vm.stackAll(side) }, enabled = s.variants.isNotEmpty(), horizontalPadding = if (hero) 8.dp else 12.dp)
        if (hero) {
            SmButton(
                null, { vm.toggleFavourite(side) },
                enabled = s.loaded,
                icon = if (s.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                kind = if (s.favourite) SmButtonKind.Tonal else SmButtonKind.Plain,
                tooltip = if (s.favourite) "Remove favourite" else "Favourite",
                contentDescription = "Favourite",
            )
            SmButton(null, { vm.importFile(side) }, icon = Icons.Rounded.FileOpen, tooltip = "Import file\u2026", contentDescription = "Import file\u2026")
            SideMoreButton(side, vm, engine, onOpenTargetCurves)
        }
        // Compare hand-off: adds this side to the Compare tab and opens it (the app does both on the view model's event).
        if (onCompare != null) SmButton("Compare", { onCompare(side) }, enabled = s.loaded)
    }
    AnimatedVisibility(visible = stacking) {
        SmText(
            (if (hero) "Browse, or use the title bar's search," else "Search or browse,") + " then pick a measurement to add to the ${side.key}'s average.",
            color = t.acText, size = d.small, maxLines = 3,
        )
    }
}

/** Puts a popup right under the control it belongs to, kept inside the window. */
private object BelowAnchor : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize,
    ) = IntOffset(
        anchorBounds.left.coerceAtMost((windowSize.width - popupContentSize.width - 8).coerceAtLeast(0)),
        (anchorBounds.bottom + 4).coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)),
    )
}

/**
 * The wide hero's More button: everything about a side that has no place in the hero (saved lists, the average and Clear
 * stack, Every reviewer, the variants and, for the target, the target curves) in one panel under the button.
 */
@Composable
private fun SideMoreButton(side: Side, vm: MatchViewModel, engine: EngineState, onOpenTargetCurves: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        SmButton(
            moreLabel(engine.side(side.key).stack.size), { open = true }, icon = Icons.Rounded.MoreVert,
            kind = if (engine.side(side.key).stack.size > 1) SmButtonKind.Tonal else SmButtonKind.Plain,
            tooltip = "Saved lists, stack, every reviewer and variants", horizontalPadding = 8.dp,
        )
        if (open) {
            Popup(popupPositionProvider = BelowAnchor, onDismissRequest = { open = false }, properties = PopupProperties(focusable = true)) {
                val keys = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { keys.requestFocus() }
                SmPane(
                    Modifier.width(340.dp).heightIn(max = 460.dp).focusRequester(keys).focusTarget()
                        .onPreviewKeyEvent { e -> (e.type == KeyEventType.KeyDown && e.key == Key.Escape).also { if (it) open = false } },
                    contentPadding = 0.dp, opaque = true,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SmText(if (side == Side.Source) "More for the source" else "More for the target", Modifier.weight(1f), weight = FontWeight.SemiBold)
                            SmButton(null, { open = false }, icon = Icons.Rounded.Close, contentDescription = "Close")
                        }
                        SideMore(side, vm, engine, onOpenTargetCurves?.let { curves -> { open = false; curves() } })
                    }
                }
            }
        }
    }
}

/**
 * The rest of a side: the target curve (target only), the members of the average with Clear stack, the saved lists
 * (My IEMs & Favourites), the variant and Every reviewer.
 */
@Composable
fun ColumnScope.SideMore(side: Side, vm: MatchViewModel, engine: EngineState, onOpenTargetCurves: (() -> Unit)? = null) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val s = engine.side(side.key)
    val focus = LocalFocusManager.current

    // The target is either an IEM / headphone (above) or a target curve (the picker): one or the other.
    if (side == Side.Target) {
        SmText("Or use a target curve", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
        // In a popup the list opens at page level (onOpenTargetCurves), so closing the popup doesn't take it along.
        if (onOpenTargetCurves == null) TargetCurvePicker(vm, engine)
        else SmButton(engine.settings.targetCurve?.let { "\u25ce ${it.name}" } ?: "Target curves\u2026", onOpenTargetCurves, Modifier.fillMaxWidth())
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
