package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.squigmatch.desktop.chrome.NativeChrome
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.desktop.chrome.TitleBarHeight
import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.Curves
import app.squigmatch.shared.Filter
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.chart.CHART_SERIES
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.chart.SeriesKey
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.TargetMode
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmNumberField
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepBadge
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.tokens.LocalSmFonts
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmTheme
import java.util.Locale

/** The tooltip of every control whose feature arrives in phase 7 (sending, applying and exporting EQ). */
const val PHASE7 = "Phase 7"

/** Below this window width the hero's buttons shrink to icons. */
private val CompactBelow = 1280.dp
private val ColumnGap = 10.dp

/** The whole Match window: title bar, match band, left / centre / right columns, bottom bar. [mica]: the window is transparent over the system backdrop. */
@Composable
fun MatchApp(model: MatchViewModel, appearance: Appearance = Appearance.fromProperties(), mica: Boolean = false, chrome: NativeChrome? = null) {
    SmTheme(appearance.spec, appearance.mode, appearance.material, SmDensity.Desktop, DesktopFonts) {
        SmBackdrop(Modifier.fillMaxSize(), blur = false, windowBacked = mica) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val compact = maxWidth < CompactBelow
                Column(Modifier.fillMaxSize()) {
                    TitleBar(model.status, model.error == null, chrome, deviceName = null, windowBacked = mica && appearance.material == SmMaterial.Glass)
                    Column(Modifier.weight(1f).padding(start = ColumnGap, end = ColumnGap, bottom = ColumnGap), verticalArrangement = Arrangement.spacedBy(ColumnGap)) {
                        Hero(model, compact)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
                            LeftColumn(model, Modifier.width(276.dp).fillMaxHeight())
                            CenterColumn(model, Modifier.weight(1f).fillMaxHeight())
                            RightColumn(model, Modifier.width(336.dp).fillMaxHeight())
                        }
                        OutputBar(model)
                    }
                }
                if (model.browsing != null) Box(Modifier.fillMaxSize().padding(top = TitleBarHeight)) { BrowseOverlay(model) }
            }
        }
    }
}

// ---------------------------------------------------------------- match band

@Composable
private fun Hero(m: MatchViewModel, compact: Boolean) {
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) {
        Row(Modifier.fillMaxWidth().height(146.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SidePanel(m, Side.Source, compact, Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.fillMaxHeight().width(44.dp), contentAlignment = Alignment.Center) {
                SmButton(null, { m.swap() }, Modifier.size(40.dp), enabled = !m.fitting, icon = Icons.Rounded.SwapHoriz, tooltip = "Swap source and target", contentDescription = "Swap source and target")
            }
            SidePanel(m, Side.Target, compact, Modifier.weight(1f).fillMaxHeight())
            ResultBlock(m, Modifier.width(if (compact) 250.dp else 300.dp).fillMaxHeight())
            FitColumn(m, Modifier.width(210.dp).fillMaxHeight())
        }
    }
}

@Composable
private fun SidePanel(m: MatchViewModel, side: Side, compact: Boolean, modifier: Modifier) {
    val t = LocalSmTokens.current
    val s = m.state?.side(side.key)
    val loaded = s?.loaded == true
    val asCurve = side == Side.Target && m.targetMode == TargetMode.Curve
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.height(32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmStepBadge(if (side == Side.Source) 1 else 2)
            SmText(if (side == Side.Source) "Source \u2014 what you have" else "Target \u2014 what you want", Modifier.weight(1f), color = t.tx2, weight = FontWeight.SemiBold)
            if (side == Side.Target) {
                SmSegmented(listOf("IEM", "Target curve"), if (asCurve) 1 else 0, { m.chooseTargetMode(if (it == 1) TargetMode.Curve else TargetMode.Iem) })
            }
        }
        SmText(
            if (loaded) s!!.short.ifBlank { s.describe } else if (asCurve) "Pick a target curve" else if (side == Side.Source) "Pick the IEM you have" else "Pick the IEM you want",
            size = 19.sp, weight = FontWeight.SemiBold, color = if (loaded) t.tx else t.tx2,
        )
        Row(Modifier.height(32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (loaded && s != null) {
                val first = s.stack.firstOrNull()
                if (s.stack.size > 1) SmChip("${s.stack.size} measurements", icon = Icons.Rounded.Person)
                else first?.reviewer?.takeIf { it.isNotBlank() }?.let { SmChip(it, icon = Icons.Rounded.Person) }
                s.rig.takeIf { it.isNotBlank() }?.let { SmChip("$it rig") }
                val hasVariants = s.variants.size > 1 && s.stack.size <= 1
                if (s.stack.size <= 1 && !hasVariants) SmChip(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers")
                if (s.mine) SmChip("Mine", icon = Icons.Rounded.Check, selected = true)
                if (hasVariants) {
                    Spacer(Modifier.weight(1f))
                    SmSegmented(s.variants.take(3), s.variant, { m.setVariant(side, it) })
                }
            } else SmChip("Nothing loaded")
        }
        Row(Modifier.height(32.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SideSearch(m, side, Modifier.weight(1f))
            if (!asCurve) {
                SmButton(if (compact) null else "Browse", { m.openBrowse(side) }, enabled = !m.fitting, icon = Icons.Rounded.TravelExplore, tooltip = "Browse the library", contentDescription = "Browse the library for the ${side.key}")
                val armed = side in m.stackArmed
                SmButton(
                    if (compact) null else "Stack", { m.toggleStackMode(side) }, icon = Icons.Rounded.Add,
                    kind = if (armed) SmButtonKind.Tonal else SmButtonKind.Plain, enabled = loaded && !m.fitting,
                    tooltip = if (armed) "The next pick is added to the stack" else "Add another measurement to the stack",
                    contentDescription = "Stack: the next pick is added to this side",
                )
                SmButton(if (compact) null else "Stack all", { m.stackAll(side) }, enabled = loaded && !m.fitting, tooltip = "Every reviewer's measurement of this model", contentDescription = "Stack every reviewer's measurement")
            }
        }
    }
}

/** One row of a search drop-down. */
private class Suggestion(val key: Any, val title: String, val detail: String, val pick: () -> Unit)

@Composable
private fun SideSearch(m: MatchViewModel, side: Side, modifier: Modifier) {
    val t = LocalSmTokens.current
    val curveMode = side == Side.Target && m.targetMode == TargetMode.Curve
    val query = m.query(side)
    val items: List<Suggestion> = if (curveMode) m.curveMatches.map { c: CurveEntry ->
        Suggestion(c.id, c.name.ifBlank { c.label }, listOf(c.reviewer, c.rig, c.category).filter { it.isNotBlank() }.joinToString(" \u00B7 ")) { m.pickCurve(c) }
    } else m.hits(side).map { h: SearchHit ->
        Suggestion(h.id, h.model.ifBlank { h.label }, listOf(h.reviewer, h.rig).filter { it.isNotBlank() }.joinToString(" \u00B7 ")) { m.pick(side, h) }
    }
    var focused by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val hint = when {
        m.fitting -> "Fitting\u2026"
        curveMode -> if (m.curvesLoading) "Loading the target curves\u2026" else "Search target curves\u2026"
        m.indexReady -> "Search IEMs\u2026"
        else -> "Loading the index\u2026"
    }
    val ready = !m.fitting && (if (curveMode) !m.curvesLoading else m.indexReady)
    Box(
        modifier.onSizeChanged { width = it.width }.onFocusChanged { focused = it.hasFocus }
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { m.clearHits(side); m.onQuery(side, ""); true } else false
            },
    ) {
        SmField(query, { m.onQuery(side, it) }, Modifier.fillMaxWidth(), enabled = ready, mono = false, align = TextAlign.Start, onEnter = { items.firstOrNull()?.pick?.invoke() })
        if (query.isEmpty()) SmText(hint, Modifier.padding(start = 11.dp).align(Alignment.CenterStart), color = t.tx2)
        if (items.isNotEmpty() && (!curveMode || focused)) {
            Popup(alignment = Alignment.TopStart, offset = IntOffset(0, with(density) { 36.dp.roundToPx() }), properties = PopupProperties(focusable = false)) {
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier.width(with(density) { width.toDp() }).height((minOf(items.size, 8) * 32 + 8).dp)
                        .shadow(10.dp, shape).background(t.s2, shape).border(1.dp, t.line2, shape).padding(4.dp),
                ) {
                    LazyColumn { items(items, key = { it.key }) { SuggestionRow(it) } }
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(item: Suggestion) {
    val t = LocalSmTokens.current
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(6.dp)).background(if (hover) t.s3 else Color.Transparent)
            .hoverable(src).clickable(onClick = item.pick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SmText(item.title, Modifier.weight(1f))
        SmText(item.detail, color = t.tx2, size = 11.5.sp)
    }
}

private fun db(v: Double?): String = v?.let { String.format(Locale.US, "%.2f", it) } ?: "\u2014"

@Composable
private fun ResultBlock(m: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    val c = m.state?.curves
    val fitted = c != null && c.errorAfter != null && c.filters.isNotEmpty()
    Column(
        modifier.drawBehind { drawRect(t.line, Offset(0f, 0f), Size(density, size.height)) }.padding(start = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        if (fitted && c != null) {
            SmText("Error up to 8 kHz", color = t.tx2)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmText("${db(c.errorBefore)} \u2192 ${db(c.errorAfter)}", color = t.acText, mono = true, size = 28.sp, weight = FontWeight.Medium)
                SmText("dB", color = t.tx2, modifier = Modifier.padding(bottom = 5.dp))
            }
            val hz = c.rangeHz
            SmText("${hz.getOrNull(0)?.toInt() ?: 20}\u2013${(hz.getOrNull(1) ?: 16000.0).toInt()} Hz: ${db(c.errorFullBefore)} \u2192 ${db(c.errorFullAfter)} dB", mono = true)
            val fittedIn = m.fitSeconds?.let { " \u00B7 fitted in ${String.format(Locale.US, "%.1f", it)} s" }.orEmpty()
            SmText("${c.filters.count { it.role == "fitted" }} filters \u00B7 preamp ${String.format(Locale.US, "%.1f", c.preamp)} dB$fittedIn", color = t.tx2)
        } else {
            SmText("No EQ yet", size = 22.sp, weight = FontWeight.SemiBold, color = t.tx2)
            SmText(c?.notes?.firstOrNull() ?: "Pick a source and a target, then press Fit EQ.", color = t.tx2, maxLines = 3)
        }
    }
}

@Composable
private fun FitColumn(m: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    val s = m.state
    val ready = s?.side("source")?.loaded == true && s.side("target").loaded && !m.fitting
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        SmButton(
            if (m.fitting) "Fitting\u2026 band ${m.fit.bands} of ${m.fit.total.takeIf { it > 0 } ?: s?.settings?.nBands ?: 0}" else "Fit EQ",
            { m.fitEq() },
            Modifier.fillMaxWidth().height(48.dp).then(if (ready) Modifier.shadow(8.dp, RoundedCornerShape(7.dp), ambientColor = t.acGlow, spotColor = t.acGlow) else Modifier),
            kind = SmButtonKind.Primary, enabled = ready || m.fitting, icon = if (m.fitting) null else Icons.Rounded.AutoFixHigh,
            textSize = if (m.fitting) 13.sp else 16.sp,
        )
        if (m.fitting) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(t.track, RoundedCornerShape(2.dp))) {
                val f = if (m.fit.total > 0) (m.fit.bands.toFloat() / m.fit.total).coerceIn(0f, 1f) else 0f
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(t.ac, RoundedCornerShape(2.dp)))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton("Stop", { m.stopFit() }, Modifier.weight(1f), enabled = m.fitting)
            SmButton("Send", {}, Modifier.weight(1f), enabled = false, kind = SmButtonKind.Tonal, icon = Icons.Rounded.Send, tooltip = PHASE7)
        }
    }
}

// ---------------------------------------------------------------- columns

@Composable
private fun LeftColumn(m: MatchViewModel, modifier: Modifier) {
    val st = m.state?.settings
    SmPane(modifier, contentPadding = 0.dp) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmStepHeader("Measurement", step = 3, trailing = {
                    SmButton(null, { m.reindex() }, icon = Icons.Rounded.Refresh, tooltip = "Re-index", contentDescription = "Download the index again")
                })
                SmText("Level match", color = LocalSmTokens.current.tx2)
                SmSegmented(listOf("300 Hz \u2013 3 kHz", "At 1 kHz"), if (st?.normMode == "frequency") 1 else 0, { m.setSetting("norm_mode", if (it == 1) "frequency" else "average") }, Modifier.fillMaxWidth())
                SmSwitchRow("711 \u2194 5128 compensation", st?.rigComp ?: true, { m.setSetting("rig_comp", it) }, hint = "match across rigs")
                SmSwitchRow("Smooth first", st?.smoothing ?: true, { m.setSetting("smoothing", it) })
                SmSwitchRow("Weight by reviewer agreement", st?.agreement ?: true, { m.setSetting("agreement", it) })
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmStepHeader("Shape the target", step = 4, trailing = { SmButton("Reset", { m.resetPrefs() }) })
                val p = st?.prefs
                PrefRow("Tilt", p?.tilt ?: 0.0, 3.0, "dB/oct", "tilt", m)
                PrefRow("Bass", p?.bass ?: 0.0, 12.0, "dB", "bass", m)
                PrefRow("Treble", p?.treble ?: 0.0, 12.0, "dB", "treble", m)
                PrefRow("Ear gain", p?.eargain ?: 0.0, 8.0, "dB", "eargain", m)
                SmSwitchRow("Add as separate filters", st?.layerPrefs ?: true, { m.setSetting("layer_prefs", it) })
            }
        }
    }
}

@Composable
private fun PrefRow(label: String, value: Double, limit: Double, unit: String, key: String, m: MatchViewModel) {
    var drag by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SmText(label, Modifier.width(52.dp))
        SmSlider(
            drag.toFloat(), { drag = it.toDouble() }, Modifier.weight(1f), valueRange = (-limit).toFloat()..limit.toFloat(), origin = 0f, ticks = listOf(0f),
            onValueChangeFinished = { m.setPref(key, Math.round(drag * 10) / 10.0) }, contentDescription = label,
        )
        SmNumberField(drag, { m.setPref(key, it.coerceIn(-limit, limit)) }, Modifier.width(92.dp), unit = unit, decimals = 1, signed = true)
    }
}

/** A legend entry that shows or hides one curve. */
@Composable
private fun LegendChip(label: String, colour: Color, off: Boolean, onToggle: () -> Unit) {
    val t = LocalSmTokens.current
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.height(28.dp).alpha(if (off) 0.55f else 1f).clip(shape).background(if (hover) t.s3 else t.s2, shape)
            .border(1.dp, if (hover) t.line2 else Color.Transparent, shape).hoverable(src).clickable(onClick = onToggle).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.size(14.dp, 3.dp).background(colour, RoundedCornerShape(2.dp)))
        SmText(label, size = 12.sp)
    }
}

@Composable
private fun CenterColumn(m: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    var hidden by remember { mutableStateOf(setOf<String>()) }
    val data = m.chartData
    val colors = ChartColors.fromScheme().copy(target = t.tx, source = t.sourceCurve, post = t.acText, eq = t.acText, error = t.errorCurve)
    val curves = m.state?.curves
    SmPane(modifier, contentPadding = 0.dp) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CHART_SERIES.filter { it.key in listOf(SeriesKey.TARGET, SeriesKey.SOURCE, SeriesKey.POST) }.forEach { s ->
                val off = s.key in hidden
                LegendChip(s.label, colors.forKey(s.key), off) { hidden = if (off) hidden - s.key else hidden + s.key }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp)) {
            if (data == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    SmText(
                        if (m.indexReady) "Pick a source and a target to see the curves." else "Loading the IEM index (the first run takes about a minute)\u2026",
                        color = t.tx2, size = 14.sp,
                    )
                }
            } else ResponseChart(data, Modifier.fillMaxSize(), colors = colors, hidden = hidden, regionFontFamily = LocalSmFonts.current.pick(false, FontWeight.SemiBold))
        }
        if (curves != null) {
            RegionStrip(curves)
            FilterTiles(curves.filters)
            ErrorHistory(curves.history)
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** The error and the boost needed in each sound region, one tile per region. */
@Composable
private fun RegionStrip(curves: Curves) {
    val t = LocalSmTokens.current
    if (curves.ranges.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        curves.ranges.forEach { r ->
            val e = r.err
            val colour = when { e == null -> t.tx2; e > 2.0 -> t.bad; e > 0.6 -> t.warn; else -> t.ok }
            Column(Modifier.weight(1f).background(t.s2, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 6.dp)) {
                SmText(r.name, color = t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SmText(r.needed?.let { String.format(Locale.US, "%+.1f dB", it) } ?: "\u2014", mono = true, size = 11.sp)
                    SmText(r.err?.let { String.format(Locale.US, "%.2f", it) } ?: "\u2014", color = colour, mono = true, size = 11.sp, weight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun FilterTiles(filters: List<Filter>) {
    val t = LocalSmTokens.current
    if (filters.isEmpty()) return
    val shown = filters.take(10)
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        shown.chunked(5).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEachIndexed { i, f ->
                    Row(
                        Modifier.weight(1f).height(46.dp).background(t.s2, RoundedCornerShape(8.dp)).padding(horizontal = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(20.dp).background(t.ac, CircleShape), contentAlignment = Alignment.Center) {
                            SmText("${r * 5 + i + 1}", color = t.onAc, size = 10.5.sp, weight = FontWeight.Bold)
                        }
                        Column {
                            SmText("${f.type} ${f.fc.toInt()} Hz", mono = true, size = 11.sp)
                            SmText(String.format(Locale.US, "%+.1f dB  Q%.2f", f.gain, f.q), mono = true, size = 10.5.sp, color = t.tx2)
                        }
                    }
                }
                repeat(5 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        if (filters.size > shown.size) SmText("+${filters.size - shown.size} more filters", color = t.tx2, size = 11.5.sp)
    }
}

/** How the error fell as bands were added: a small line. */
@Composable
private fun ErrorHistory(history: List<List<Double>>) {
    val t = LocalSmTokens.current
    if (history.size < 2) return
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SmText("Error by number of bands", color = t.tx2)
        val line = t.acText
        val axis = t.line2
        Box(Modifier.weight(1f).height(40.dp).drawBehind {
            val maxBands = history.maxOf { it[0] }.coerceAtLeast(1.0)
            val maxErr = history.maxOf { it[1] }.coerceAtLeast(1e-6)
            val pad = 6.dp.toPx()
            val base = size.height - 5.dp.toPx()
            fun x(n: Double) = (pad + n / maxBands * (size.width - 2 * pad)).toFloat()
            fun y(v: Double) = (base - (size.height - 10.dp.toPx()) * (v / maxErr)).toFloat()
            drawLine(axis, Offset(pad, base), Offset(size.width - pad, base), 1.dp.toPx())
            val path = Path()
            history.forEachIndexed { i, h -> if (i == 0) path.moveTo(x(h[0]), y(h[1])) else path.lineTo(x(h[0]), y(h[1])) }
            drawPath(path, line, style = Stroke(2.dp.toPx()))
            history.forEach { h -> drawCircle(line, 2.5.dp.toPx(), Offset(x(h[0]), y(h[1]))) }
        })
    }
}

@Composable
private fun RightColumn(m: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    val st = m.state?.settings
    val lim = st?.effectiveLimits
    val lock = st?.locked.orEmpty()
    SmPane(modifier, contentPadding = 0.dp) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SmStepHeader("Fit settings", step = 5)
                Column(Modifier.fillMaxWidth().background(t.acs, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).background(if (st?.deviceConnected == true) t.ok else t.onAcs.copy(alpha = 0.6f), CircleShape))
                        SmText(st?.device?.ifBlank { null } ?: "Equalizer APO / Peace (PC)", color = t.onAcs, size = 13.5.sp, weight = FontWeight.SemiBold)
                    }
                    SmText("${st?.nBands ?: 10} bands \u00B7 up to ${st?.bandCap ?: 100}", color = t.onAcs.copy(alpha = 0.85f), size = 12.sp)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmText("Bands", color = t.tx2)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val presets = m.state?.presets ?: listOf(5, 8, 10, 15, 20, 30, 50, 100)
                    presets.forEach { n ->
                        val on = n == st?.nBands
                        val cap = st?.bandCap ?: 100
                        SmButton(
                            "$n", { m.setSetting("n_bands", n) }, Modifier.weight(1f),
                            kind = if (on) SmButtonKind.Primary else SmButtonKind.Plain, enabled = n <= cap,
                            horizontalPadding = 0.dp, tooltip = if (n > cap) "More than ${st?.device?.ifBlank { null } ?: "the device"} takes" else null,
                        )
                    }
                }
                SmSwitchRow("Max out", st?.maxOut ?: false, { m.setSetting("max_out", it) }, hint = "follow the target as closely as allowed")
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                fun by(k: String) = lock[k]
                LimitRow(
                    LimitCell("Match from", lim?.min ?: 20.0, "Hz", 0, by("min")) { m.setLimit("min", it) },
                    LimitCell("to", lim?.max ?: 16000.0, "Hz", 0, by("max")) { m.setLimit("max", it) },
                )
                LimitRow(
                    LimitCell("Max boost", lim?.boost ?: 12.0, "dB", 1, by("boost")) { m.setLimit("boost", it) },
                    LimitCell("Max cut", lim?.cut ?: -18.0, "dB", 1, by("cut")) { m.setLimit("cut", it) },
                )
                LimitRow(
                    LimitCell("Max Q", lim?.q ?: 10.0, "", 1, by("q")) { m.setLimit("q", it) },
                    LimitCell("Trust less above", lim?.rolloff ?: 8000.0, "Hz", 0, null) { m.setLimit("rolloff", it) },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { LimitField(LimitCell("Treble boost cap", lim?.cap ?: 6.0, "dB", 1, null) { m.setLimit("cap", it) }) }
                    Box(Modifier.weight(1f).height(32.dp), contentAlignment = Alignment.CenterStart) {
                        val by = lock.values.firstOrNull()
                        if (by != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Lock, null, Modifier.size(15.dp), tint = t.tx2)
                            SmText("Set by $by", color = t.tx2, size = 11.5.sp)
                        }
                    }
                }
            }
            Column {
                SmSwitchRow("Shelf filters", (st?.useShelves ?: true) && st?.shelvesLocked != true, { m.setSetting("use_shelves", it) }, enabled = st?.shelvesLocked != true)
            }
        }
    }
}

private class LimitCell(val label: String, val value: Double, val unit: String, val decimals: Int, val lockedBy: String?, val onCommit: (Double) -> Unit)

@Composable
private fun LimitRow(a: LimitCell, b: LimitCell?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) { LimitField(a) }
        Box(Modifier.weight(1f)) { if (b != null) LimitField(b) }
    }
}

@Composable
private fun LimitField(c: LimitCell) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SmText(c.label, color = LocalSmTokens.current.tx2)
        SmNumberField(c.value, c.onCommit, Modifier.fillMaxWidth(), unit = c.unit, decimals = c.decimals, locked = c.lockedBy != null, lockedBy = c.lockedBy)
    }
}

// ---------------------------------------------------------------- bottom bar

@Composable
private fun OutputBar(m: MatchViewModel) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth().height(56.dp), contentPadding = 0.dp) {
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton("Push to Equalizer APO", {}, enabled = false, kind = SmButtonKind.Primary, icon = Icons.Rounded.DesktopWindows, tooltip = PHASE7)
            SmButton("Send to device", {}, enabled = false, icon = Icons.Rounded.Send, tooltip = PHASE7)
            Box(Modifier.size(1.dp, 28.dp).background(t.line2))
            SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
            Box {
                SmSegmented(listOf("APO", "ParametricEQ", "Wavelet", "Wavelet clone"), 0, {}, enabled = false)
                SmTooltipLayer(PHASE7)
            }
            SmButton("Save\u2026", {}, enabled = false, icon = Icons.Rounded.Save, tooltip = PHASE7)
            SmButton(null, {}, enabled = false, icon = Icons.Rounded.ContentCopy, tooltip = PHASE7, contentDescription = "Copy to the clipboard")
            Box(Modifier.weight(1f))
            val msg = m.error ?: m.notice
            if (msg != null) SmText(msg, Modifier.width(560.dp), color = if (m.error != null) t.bad else t.tx2, align = TextAlign.End, maxLines = 2)
        }
    }
}
