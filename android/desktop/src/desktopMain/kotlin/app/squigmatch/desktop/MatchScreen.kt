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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.squigmatch.shared.Engine
import app.squigmatch.shared.Filter
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.chart.CHART_SERIES
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.chart.SeriesKey
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import java.util.Locale

private const val PHASE7 = "Phase 7"

private fun settingsOf(block: JsonObjectBuilder.() -> Unit) = Engine.settings(block)

/** The whole Match window: title strip, match band, left / centre / right columns, bottom bar. [mica] leaves the window colour to the system backdrop. */
@Composable
fun MatchApp(model: MatchModel, tokens: Tokens, mica: Boolean = false) {
    val typography = Typography(labelSmall = TextStyle(fontFamily = Fonts.mono, fontSize = 10.sp))
    MaterialTheme(colorScheme = tokens.scheme(), typography = typography) {
        CompositionLocalProvider(LocalTokens provides tokens) { MatchScreen(model, tokens, mica) }
    }
}

private fun Modifier.wash(t: Tokens, mica: Boolean): Modifier =
    this.then(if (mica) Modifier else Modifier.background(t.bg)).drawBehind {
        if (debugOff("wash")) return@drawBehind
        val w = size.width
        val h = size.height
        fun blob(cx: Float, cy: Float, r: Float, c: Color) = drawRect(Brush.radialGradient(listOf(c, Color.Transparent), Offset(cx, cy), r))
        blob(w * 0.12f, h * 0.08f, 900f, t.washA)
        blob(w * 0.92f, h * 0.92f, 900f, t.washB)
        blob(w * 0.60f, h * 0.40f, 700f, t.washC)
    }

private fun Modifier.pane(t: Tokens): Modifier = this.clip(RoundedCornerShape(12.dp))
    .background(t.s1.copy(alpha = t.panelAlpha), RoundedCornerShape(12.dp))
    .border(1.dp, t.line, RoundedCornerShape(12.dp))

@Composable
private fun MatchScreen(m: MatchModel, t: Tokens, mica: Boolean) {
    Column(Modifier.fillMaxSize().wash(t, mica)) {
        TitleStrip(m, t)
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Hero(m, t)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LeftColumn(m, t, Modifier.width(276.dp).fillMaxHeight())
                CenterColumn(m, t, Modifier.weight(1f).fillMaxHeight())
                RightColumn(m, t, Modifier.width(336.dp).fillMaxHeight())
            }
            OutputBar(m, t)
        }
    }
}

@Composable
private fun TitleStrip(m: MatchModel, t: Tokens) {
    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(20.dp).drawBehind {
            val p = Path().apply {
                moveTo(size.width * 0.1f, size.height * 0.65f)
                cubicTo(size.width * 0.3f, size.height * 0.15f, size.width * 0.45f, size.height * 0.15f, size.width * 0.55f, size.height * 0.5f)
                cubicTo(size.width * 0.7f, size.height * 0.85f, size.width * 0.8f, size.height * 0.85f, size.width * 0.9f, size.height * 0.35f)
            }
            drawPath(p, t.ac, style = Stroke(2.2f * density, cap = StrokeCap.Round))
        })
        UiText("SquigMatch", weight = FontWeight.SemiBold, modifier = Modifier.padding(end = 8.dp))
        Box(Modifier.height(34.dp).background(t.s1, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            UiText("IEMs", weight = FontWeight.SemiBold)
        }
        Box(Modifier.weight(1f))
        UiText(m.status, color = t.tx2, size = 12f, modifier = Modifier.width(420.dp), align = TextAlign.End)
        Box(Modifier.size(8.dp).background(if (m.error == null && m.indexReady) t.ok else t.tx2, CircleShape))
    }
}

// ---------------------------------------------------------------- match band

@Composable
private fun Hero(m: MatchModel, t: Tokens) {
    Row(Modifier.fillMaxWidth().height(158.dp).pane(t).padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SidePicker("source", 1, "Source: what you have", m, t, Modifier.weight(1f))
        Box(Modifier.height(130.dp).width(44.dp), contentAlignment = Alignment.Center) {
            val src = remember { MutableInteractionSource() }
            val hover by src.collectIsHoveredAsState()
            Box(
                Modifier.size(40.dp).background(if (hover) t.s3 else t.s2, CircleShape).border(1.dp, t.line2, CircleShape)
                    .hoverable(src).clickable { m.swap() },
                contentAlignment = Alignment.Center,
            ) { UiIcon(Icons.Rounded.SwapHoriz) }
        }
        SidePicker("target", 2, "Target: what you want", m, t, Modifier.weight(1f))
        ResultBlock(m, t, Modifier.width(300.dp))
        FitColumn(m, t, Modifier.width(210.dp))
    }
}

@Composable
private fun SidePicker(side: String, step: Int, label: String, m: MatchModel, t: Tokens, modifier: Modifier) {
    val s = m.state?.side(side)
    val hits = if (side == "source") m.sourceHits else m.targetHits
    val query = if (side == "source") m.sourceQuery else m.targetQuery
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepBadge(step); UiText(label, color = t.tx2, size = 12f, weight = FontWeight.SemiBold)
        }
        UiText(
            if (s?.loaded == true) s.short.ifBlank { s.describe } else if (side == "source") "Pick the IEM you have" else "Pick the IEM you want",
            size = 19f, weight = FontWeight.SemiBold, color = if (s?.loaded == true) t.tx else t.tx2,
        )
        Row(Modifier.height(24.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (s?.loaded == true) {
                s.stack.firstOrNull()?.reviewer?.takeIf { it.isNotBlank() }?.let { Chip(it) }
                s.rig.takeIf { it.isNotBlank() }?.let { Chip("$it rig") }
                Chip(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers")
                if (s.mine) Chip("Mine")
            } else Chip("Nothing loaded")
        }
        SearchField(query, { m.onQuery(side, it) }, hits, { m.pick(side, it) }, { m.clearHits(side) }, m.indexReady, t)
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, hits: List<SearchHit>, onPick: (SearchHit) -> Unit, onClear: () -> Unit, ready: Boolean, t: Tokens) {
    var width by remember { mutableStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        Row(
            Modifier.fillMaxWidth().height(32.dp).background(if (hover || focused) t.s3 else t.s2, shape)
                .border(1.dp, if (focused) t.ac else t.line2, shape)
                .drawBehind { drawRect(if (focused) t.ac else t.line3, Offset(6f, size.height - 2f), Size(size.width - 12f, 2f)) }
                .hoverable(src).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UiIcon(Icons.Rounded.Search, tint = t.tx2)
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) UiText(if (ready) "Search IEMs\u2026" else "Loading the index\u2026", color = t.tx2, size = 13f)
                BasicTextField(
                    query, onQuery, singleLine = true, enabled = ready,
                    modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused }
                        .onKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onClear(); true }
                            else if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && hits.isNotEmpty()) { onPick(hits.first()); true }
                            else false
                        },
                    textStyle = TextStyle(color = t.tx, fontSize = 13.sp, fontFamily = Fonts.text), cursorBrush = SolidColor(t.ac),
                )
            }
        }
        if (hits.isNotEmpty()) {
            Popup(alignment = Alignment.TopStart, offset = IntOffset(0, with(density) { 36.dp.roundToPx() }), properties = PopupProperties(focusable = false)) {
                Column(
                    Modifier.width(with(density) { width.toDp() }).height((minOf(hits.size, 8) * 32 + 8).dp)
                        .shadow(10.dp, RoundedCornerShape(10.dp)).background(t.s2, RoundedCornerShape(10.dp)).border(1.dp, t.line2, RoundedCornerShape(10.dp)).padding(4.dp),
                ) {
                    LazyColumn {
                        items(hits, key = { it.id }) { h ->
                            val rs = remember { MutableInteractionSource() }
                            val rh by rs.collectIsHoveredAsState()
                            Row(
                                Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(6.dp)).background(if (rh) t.s3 else Color.Transparent)
                                    .hoverable(rs).clickable { onPick(h) }.padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                UiText(h.model.ifBlank { h.label }, modifier = Modifier.weight(1f), size = 13f)
                                UiText(listOf(h.reviewer, h.rig).filter { it.isNotBlank() }.joinToString(" \u00B7 "), color = t.tx2, size = 11.5f)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun db(v: Double?): String = v?.let { String.format(Locale.US, "%.2f", it) } ?: "\u2014"

@Composable
private fun ResultBlock(m: MatchModel, t: Tokens, modifier: Modifier) {
    val c = m.state?.curves
    val fitted = c != null && c.errorAfter != null && c.filters.isNotEmpty()
    Column(
        modifier.fillMaxHeight().drawBehind { drawRect(t.line, Offset(0f, 0f), Size(density, size.height)) }.padding(start = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        if (fitted && c != null) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiText("${db(c.errorBefore)} \u2192 ${db(c.errorAfter)}", color = t.acText, mono = true, size = 28f, weight = FontWeight.Medium)
                UiText("dB", color = t.tx2, size = 12.5f, modifier = Modifier.padding(bottom = 5.dp))
            }
            UiText("Error up to 8 kHz, before \u2192 after", color = t.tx2, size = 12f)
            val hz = c.rangeHz
            UiText("${hz.getOrNull(0)?.toInt() ?: 20}\u2013${(hz.getOrNull(1) ?: 16000.0).toInt()} Hz: ${db(c.errorFullBefore)} \u2192 ${db(c.errorFullAfter)} dB", size = 12f, mono = true)
            UiText("${c.filters.count { it.role == "fitted" }} filters \u00B7 preamp ${String.format(Locale.US, "%.1f", c.preamp)} dB", size = 12f, color = t.tx2)
        } else {
            UiText("No EQ yet", size = 22f, weight = FontWeight.SemiBold, color = t.tx2)
            UiText(c?.notes?.firstOrNull() ?: "Pick a source and a target, then press Fit EQ.", color = t.tx2, size = 12f, maxLines = 3)
        }
    }
}

@Composable
private fun FitColumn(m: MatchModel, t: Tokens, modifier: Modifier) {
    val s = m.state
    val ready = s?.side("source")?.loaded == true && s.side("target").loaded && !m.fitting
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Box(
            Modifier.fillMaxWidth().height(48.dp)
                .then(if (ready) Modifier.shadow(8.dp, RoundedCornerShape(10.dp), ambientColor = t.acGlow, spotColor = t.acGlow) else Modifier)
                .background(if (m.fitting) t.ac else if (!ready) t.s2 else if (hover) t.acHover else t.ac, RoundedCornerShape(10.dp))
                .then(if (!ready && !m.fitting) Modifier.border(1.dp, t.line2, RoundedCornerShape(10.dp)) else Modifier).hoverable(src)
                .clickable(enabled = ready) { m.fitEq() },
            contentAlignment = Alignment.Center,
        ) {
            UiText(
                if (m.fitting) "Fitting\u2026 band ${m.fit.bands} of ${m.fit.total.takeIf { it > 0 } ?: s?.settings?.nBands ?: 0}" else "Fit EQ",
                color = if (ready || m.fitting) t.onAc else t.tx2, size = if (m.fitting) 13f else 16f, weight = FontWeight.Bold,
            )
        }
        if (m.fitting) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(t.track, RoundedCornerShape(2.dp))) {
                val f = if (m.fit.total > 0) (m.fit.bands.toFloat() / m.fit.total).coerceIn(0f, 1f) else 0f
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(t.ac, RoundedCornerShape(2.dp)))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn("Stop", { m.stopFit() }, Modifier.weight(1f), enabled = m.fitting)
            Btn("Send", {}, Modifier.weight(1f), enabled = false, kind = BtnKind.Tonal, tooltip = PHASE7)
        }
    }
}

// ---------------------------------------------------------------- columns

@Composable
private fun SectionHead(step: Int, title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StepBadge(step); UiText(title, size = 13.5f, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f)); trailing?.invoke()
    }
}

@Composable
private fun LeftColumn(m: MatchModel, t: Tokens, modifier: Modifier) {
    val st = m.state?.settings
    Column(modifier.pane(t).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            SectionHead(3, "Measurement")
            UiText("Level match", color = t.tx2, size = 12f, modifier = Modifier.padding(bottom = 6.dp))
            Seg(listOf("300 Hz \u2013 3 kHz", "At 1 kHz"), if (st?.normMode == "frequency") 1 else 0, { i ->
                m.setSettings(settingsOf { put("norm_mode", if (i == 1) "frequency" else "average") })
            })
            Box(Modifier.height(6.dp))
            SwitchRow("711 \u2194 5128 compensation", st?.rigComp ?: true, { m.setSetting("rig_comp", it) }, hint = "match across rigs")
            SwitchRow("Smooth first", st?.smoothing ?: true, { m.setSetting("smoothing", it) })
            SwitchRow("Weight by reviewer agreement", st?.agreement ?: true, { m.setSetting("agreement", it) })
        }
        Column {
            SectionHead(4, "Shape the target") {
                Btn("Reset", {
                    m.setSettings(settingsOf {
                        put("prefs", settingsOf { put("tilt", 0.0); put("bass", 0.0); put("treble", 0.0); put("eargain", 0.0) })
                    })
                })
            }
            val p = st?.prefs
            UiText("Tilt in dB per octave, the rest in dB", color = t.tx2, size = 11.5f, modifier = Modifier.padding(bottom = 4.dp))
            PrefRow("Tilt", p?.tilt ?: 0.0, 3.0, "", "tilt", m)
            PrefRow("Bass", p?.bass ?: 0.0, 12.0, "", "bass", m)
            PrefRow("Treble", p?.treble ?: 0.0, 12.0, "", "treble", m)
            PrefRow("Ear gain", p?.eargain ?: 0.0, 8.0, "", "eargain", m)
            SwitchRow("Add as separate filters", st?.layerPrefs ?: true, { m.setSetting("layer_prefs", it) })
        }
    }
}

@Composable
private fun PrefRow(label: String, value: Double, limit: Double, unit: String, key: String, m: MatchModel) {
    var drag by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UiText(label, modifier = Modifier.width(58.dp), size = 13f)
        GlassSlider(drag, -limit..limit, { drag = it }, { m.setPref(key, Math.round(it * 10) / 10.0) }, Modifier.weight(1f))
        NumField(drag, { m.setPref(key, it.coerceIn(-limit, limit)) }, Modifier.width(72.dp), unit = unit, decimals = 1, signed = true)
    }
}

@Composable
private fun CenterColumn(m: MatchModel, t: Tokens, modifier: Modifier) {
    var hidden by remember { mutableStateOf(setOf<String>()) }
    val data = m.chartData
    val colors = ChartColors.fromScheme()
    Column(modifier.pane(t)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CHART_SERIES.filter { it.key in listOf(SeriesKey.TARGET, SeriesKey.SOURCE, SeriesKey.POST) }.forEach { s ->
                val off = s.key in hidden
                val src = remember { MutableInteractionSource() }
                val hv by src.collectIsHoveredAsState()
                Row(
                    Modifier.height(28.dp).alpha(if (off) 0.45f else 1f).clip(RoundedCornerShape(14.dp))
                        .background(t.s2).border(1.dp, if (hv) t.line2 else Color.Transparent, RoundedCornerShape(14.dp))
                        .hoverable(src).clickable { hidden = if (off) hidden - s.key else hidden + s.key }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(Modifier.size(14.dp, 3.dp).background(colors.forKey(s.key), RoundedCornerShape(2.dp)))
                    UiText(s.label, size = 12f)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp)) {
            if (data == null || debugOff("chart")) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    UiText(
                        if (m.indexReady) "Pick a source and a target to see the curves." else "Loading the IEM index (the first run takes about a minute)\u2026",
                        color = t.tx2, size = 14f,
                    )
                }
            } else ResponseChart(data, Modifier.fillMaxSize(), colors = colors, hidden = hidden, regionFontFamily = Fonts.text)
        }
        FilterGrid(m.state?.curves?.filters.orEmpty(), t)
    }
}

@Composable
private fun FilterGrid(filters: List<Filter>, t: Tokens) {
    if (filters.isEmpty()) { Box(Modifier.height(10.dp)); return }
    val shown = filters.take(10)
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        shown.chunked(5).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEachIndexed { i, f ->
                    val n = r * 5 + i + 1
                    Row(
                        Modifier.weight(1f).height(46.dp).background(t.s2, RoundedCornerShape(8.dp)).padding(horizontal = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(20.dp).background(t.ac, CircleShape), contentAlignment = Alignment.Center) {
                            UiText("$n", color = t.onAc, size = 10.5f, weight = FontWeight.Bold)
                        }
                        Column {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                UiText(f.type, size = 11f, weight = FontWeight.SemiBold)
                                UiText("${f.fc.toInt()} Hz", mono = true, size = 11f)
                            }
                            UiText(String.format(Locale.US, "%+.1f dB \u00B7 Q %.1f", f.gain, f.q), mono = true, size = 10.5f, color = t.tx2)
                        }
                    }
                }
                repeat(5 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        if (filters.size > shown.size) UiText("+${filters.size - shown.size} more filters", color = t.tx2, size = 11.5f)
    }
}

@Composable
private fun RightColumn(m: MatchModel, t: Tokens, modifier: Modifier) {
    val st = m.state?.settings
    val lim = st?.effectiveLimits
    Column(modifier.pane(t).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            SectionHead(5, "Fit settings")
            Column(Modifier.fillMaxWidth().background(t.acs, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (st?.deviceConnected == true) t.ok else t.tx2, CircleShape))
                    UiText(st?.device?.ifBlank { null } ?: "Equalizer APO / Peace (PC)", color = t.onAcs, size = 13.5f, weight = FontWeight.SemiBold)
                }
                UiText("${st?.nBands ?: 10} bands \u00B7 up to ${st?.bandCap ?: 100}", color = t.onAcs.copy(alpha = 0.85f), size = 12f)
            }
        }
        Column {
            UiText("Bands", color = t.tx2, size = 12f, modifier = Modifier.padding(bottom = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val presets = m.state?.presets ?: listOf(5, 8, 10, 15, 20, 30, 50, 100)
                presets.forEach { n ->
                    val on = n == st?.nBands
                    val dis = n > (st?.bandCap ?: 100)
                    val src = remember { MutableInteractionSource() }
                    val hv by src.collectIsHoveredAsState()
                    Box(
                        Modifier.weight(1f).height(32.dp).alpha(if (dis) 0.35f else 1f).clip(RoundedCornerShape(7.dp))
                            .background(if (on) t.ac else if (hv && !dis) t.s3 else t.s2)
                            .border(1.dp, if (on) Color.Transparent else t.line2, RoundedCornerShape(7.dp))
                            .hoverable(src).clickable(enabled = !dis) { m.setSetting("n_bands", n) },
                        contentAlignment = Alignment.Center,
                    ) { UiText("$n", color = if (on) t.onAc else t.tx, size = 12.5f, weight = FontWeight.SemiBold, mono = true) }
                }
            }
            Box(Modifier.height(6.dp))
            SwitchRow("Max out", st?.maxOut ?: false, { m.setSetting("max_out", it) }, hint = "follow the target as closely as allowed")
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val lock = st?.locked.orEmpty()
            fun note(k: String) = lock[k]?.let { "Set by $it" }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LimitField("Match from", lim?.min ?: 20.0, "Hz", 0, lock.containsKey("min"), note("min"), Modifier.weight(1f)) { m.setLimit("min", it) }
                LimitField("to", lim?.max ?: 16000.0, "Hz", 0, lock.containsKey("max"), note("max"), Modifier.weight(1f)) { m.setLimit("max", it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LimitField("Max boost", lim?.boost ?: 12.0, "dB", 1, lock.containsKey("boost"), note("boost"), Modifier.weight(1f)) { m.setLimit("boost", it) }
                LimitField("Max cut", lim?.cut ?: -18.0, "dB", 1, lock.containsKey("cut"), note("cut"), Modifier.weight(1f)) { m.setLimit("cut", it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LimitField("Max Q", lim?.q ?: 10.0, "", 1, lock.containsKey("q"), note("q"), Modifier.weight(1f)) { m.setLimit("q", it) }
                LimitField("Trust less above", lim?.rolloff ?: 8000.0, "Hz", 0, false, null, Modifier.weight(1f)) { m.setLimit("rolloff", it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LimitField("Treble boost cap", lim?.cap ?: 6.0, "dB", 1, false, null, Modifier.weight(1f)) { m.setLimit("cap", it) }
                Box(Modifier.weight(1f))
            }
        }
        Column {
            SwitchRow("Shelf filters", (st?.useShelves ?: true) && st?.shelvesLocked != true, { m.setSetting("use_shelves", it) }, enabled = st?.shelvesLocked != true)
        }
    }
}

@Composable
private fun LimitField(label: String, value: Double, unit: String, decimals: Int, locked: Boolean, note: String?, modifier: Modifier, onCommit: (Double) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        UiText(label, color = LocalTokens.current.tx2, size = 12f)
        NumField(value, onCommit, Modifier.fillMaxWidth(), unit = unit, decimals = decimals, locked = locked, lockNote = note)
    }
}

// ---------------------------------------------------------------- bottom bar

@Composable
private fun OutputBar(m: MatchModel, t: Tokens) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).pane(t).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UiText("Output", color = t.tx2, size = 12f, weight = FontWeight.SemiBold)
        Btn("Push to Equalizer APO", {}, enabled = false, kind = BtnKind.Primary, tooltip = PHASE7)
        Btn("Send to device", {}, enabled = false, tooltip = PHASE7)
        Box(Modifier.size(1.dp, 28.dp).background(t.line2))
        UiText("Export", color = t.tx2, size = 12f, weight = FontWeight.SemiBold)
        Btn("Export\u2026", {}, enabled = false, tooltip = PHASE7)
        Box(Modifier.weight(1f))
        val msg = m.error ?: m.notice
        if (msg != null) UiText(msg, color = if (m.error != null) t.bad else t.tx2, size = 12f, modifier = Modifier.width(560.dp), align = TextAlign.End, maxLines = 2)
    }
}
