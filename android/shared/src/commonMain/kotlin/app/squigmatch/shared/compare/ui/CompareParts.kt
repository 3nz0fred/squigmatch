package app.squigmatch.shared.compare.ui

import app.squigmatch.shared.compare.SetsConfirm
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.compare.CMP_TILT_FIELDS
import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpSetRow
import app.squigmatch.shared.compare.CmpShare
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.SIMILAR_BAND_RANGES
import app.squigmatch.shared.compare.SIMILAR_RIG_POLICIES
import app.squigmatch.shared.compare.SharedCompareUi
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.SimilarProgressDto
import app.squigmatch.shared.compare.SimilarRow
import app.squigmatch.shared.compare.cmpColourForSurface
import app.squigmatch.shared.compare.cmpCurveSubtitle
import app.squigmatch.shared.compare.cmpImbalanceText
import app.squigmatch.shared.compare.cmpOffsetText
import app.squigmatch.shared.compare.cmpParseHexColour
import app.squigmatch.shared.compare.cmpReferenceSubtitle
import app.squigmatch.shared.compare.cmpSnapOffset
import app.squigmatch.shared.compare.cmpSnapTilt
import app.squigmatch.shared.compare.cmpValue
import app.squigmatch.shared.match.ui.TargetCurveList
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.components.smFocusRing
import app.squigmatch.shared.ui.components.smInteraction
import java.util.Locale
import kotlin.math.log10

@Composable
internal fun CmpDot(hex: String, surfaceArgb: Int, sizeDp: Int = 12, dashed: Boolean = false) {
    val t = LocalSmTokens.current
    val argb = cmpColourForSurface(cmpParseHexColour(hex) ?: 0xFF808080.toInt(), surfaceArgb)
    val shape = RoundedCornerShape(4.dp)
    if (dashed) {
        Box(Modifier.size(sizeDp.dp).border(2.dp, Color(argb).takeIf { hex.isNotBlank() } ?: t.tx2, shape))
    } else {
        Box(Modifier.size(sizeDp.dp).background(Color(argb), shape))
    }
}

@Composable
internal fun EqSparkline(freqs: List<Float>, eq: List<Float>, colour: Color, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    Canvas(modifier.size(width = 88.dp, height = 24.dp)) {
        val midY = size.height / 2f
        drawLine(t.line2, Offset(0f, midY), Offset(size.width, midY), 1.dp.toPx())
        if (freqs.size < 2 || eq.size != freqs.size) return@Canvas
        val lf0 = log10(20.0)
        val lf1 = log10(20000.0)
        val path = Path()
        for (i in eq.indices) {
            val f = freqs[i].toDouble().coerceIn(20.0, 20000.0)
            val x = ((log10(f) - lf0) / (lf1 - lf0) * size.width).toFloat()
            val y = (midY - (eq[i].coerceIn(-8f, 8f) / 8f) * (midY - 2f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, colour, style = Stroke(width = 1.6.dp.toPx()))
    }
}

/**
 * A row's own action as an icon: a full button on the phone; on the PC a small unboxed one, so the names beside it keep
 * their room.
 */
@Composable
internal fun CmpIconButton(icon: ImageVector, description: String, onClick: () -> Unit, tooltip: String = description, size: Int = 28) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    if (d.target > 40.dp) {
        SmButton(null, onClick, icon = icon, tooltip = tooltip, contentDescription = description)
        return
    }
    val src = remember { MutableInteractionSource() }
    val st = src.smInteraction(true)
    Box(
        Modifier.size(size.dp).smFocusRing(st.focused, 6.dp, t.acText).clip(RoundedCornerShape(6.dp))
            .background(if (st.pressed) t.s4 else if (st.hovered) t.s3 else Color.Transparent)
            .hoverable(src).clickable(src, null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = if (st.hovered) t.tx else t.tx2)
        SmTooltipLayer(tooltip)
    }
}

/**
 * One ranked match: two compact lines and the EQ into it. "Use as target" and "Add to graph" are icons on the row (on the
 * phone, two buttons under a ticked row).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SimilarListRow(
    rank: Int,
    row: SimilarRow,
    freqs: List<Float>,
    onGraph: Boolean,
    swatchColour: Color,
    closenessFrac: Float,
    onToggle: () -> Unit,
    onUseTarget: () -> Unit,
    onAddCompare: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val phone = d.target > 40.dp
    val shape = RoundedCornerShape(9.dp)
    val borderCol = if (onGraph) swatchColour else Color.Transparent
    val inkCol = if (onGraph) swatchColour else t.tx2
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.s2, shape).border(1.dp, borderCol, shape)
            .clickable(role = Role.Checkbox, onClick = onToggle).semantics { selected = onGraph }
            .padding(horizontal = 7.dp, vertical = 6.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Box(
                Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                    .background(if (onGraph) swatchColour else Color.Transparent)
                    .border(1.5.dp, if (onGraph) swatchColour else t.tx2, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (onGraph) Icon(Icons.Rounded.Check, null, Modifier.size(13.dp), tint = if (t.dark) Color(0xFF111111) else Color.White)
            }
            SmText("$rank", Modifier.width(16.dp), color = t.tx2, size = d.small, mono = true)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                SmText(row.model, weight = FontWeight.SemiBold, size = 12.5.sp, maxLines = 2)
                // the figures go under the reviewer's name where both do not fit, so neither is cut
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp), itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    SmText(row.reviewer, color = t.tx2, size = d.small, maxLines = 2)
                    Box(Modifier.width(28.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(t.track)) {
                        Box(Modifier.fillMaxWidth(closenessFrac.coerceIn(0.08f, 1f)).height(5.dp).background(t.ok))
                    }
                    SmText(String.format(Locale.US, "%.2f dB", row.rms), size = d.small, weight = FontWeight.SemiBold, mono = true)
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                EqSparkline(freqs, row.eq, inkCol)
                SmText(String.format(Locale.US, "%d bands → %.2f", row.bands, row.residual), color = t.tx2, size = 10.5.sp)
            }
            if (!phone) Column {
                CmpIconButton(Icons.Rounded.MyLocation, "Use ${row.model} as target", onUseTarget, "Use as target", 22)
                CmpIconButton(Icons.Rounded.Add, "Add ${row.model} to graph", onAddCompare, "Add to graph", 22)
            }
        }
        if (phone && onGraph) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.End)) {
                SmButton("Use as target", onUseTarget, kind = SmButtonKind.Tonal, horizontalPadding = 8.dp)
                SmButton("Add to graph", onAddCompare, horizontalPadding = 8.dp)
            }
        }
    }
}

@Composable
internal fun CmpCurveRow(
    curve: CmpCurve,
    series: CmpSeries?,
    isBaseline: Boolean,
    isSimilarBase: Boolean,
    surfaceArgb: Int,
    onToggleHide: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
    /** Its distance from the Find similar base, while results are shown. */
    apart: Double? = null,
    selected: Boolean = false,
) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (selected) t.acs else t.s2, shape)
            .then(if (isBaseline || isSimilarBase) Modifier.border(1.5.dp, t.acOutline, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        CmpDot(curve.colour, surfaceArgb, 13, dashed = curve.isTarget)
        Column(Modifier.weight(1f).alpha(if (curve.hidden) 0.5f else 1f)) {
            SmText(curve.title(), weight = FontWeight.SemiBold, size = 12.sp, maxLines = 3)
            val sub = buildList {
                cmpCurveSubtitle(curve).takeIf { it.isNotBlank() }?.let(::add)
                if (apart != null) add(cmpApartText(apart))
                if (isBaseline) add("Baseline")
            }.joinToString(" · ")
            if (isSimilarBase || sub.isNotBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (isSimilarBase) {
                        Box(Modifier.background(t.acs, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp)) {
                            SmText("BASE", color = t.onAcs, size = 9.5.sp, weight = FontWeight.Bold)
                        }
                    }
                    SmText(sub, color = t.tx2, size = 11.sp, maxLines = 2)
                }
            }
            if (series?.imbalance?.flag == true) SmText("Channel imbalance detected", color = t.bad, size = 11.sp, maxLines = 2)
        }
        Row {
            CmpIconButton(
                if (curve.hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                if (curve.hidden) "Show ${curve.title()}" else "Hide ${curve.title()}", onToggleHide,
                if (curve.hidden) "Show" else "Hide", 26,
            )
            CmpIconButton(Icons.Rounded.Close, "Remove ${curve.title()}", onRemove, "Remove", 26)
        }
    }
}

internal fun cmpApartText(rms: Double): String = String.format(Locale.US, "%.2f dB apart", rms)

/** A ticked match in the curve list: it is on the graph without being part of the comparison. */
@Composable
internal fun CmpMatchRow(row: SimilarRow, colour: String, surfaceArgb: Int, onRemove: () -> Unit) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().background(t.s2, shape).padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        CmpDot(colour, surfaceArgb, 13)
        Column(Modifier.weight(1f)) {
            SmText(row.model, weight = FontWeight.SemiBold, size = 12.sp, maxLines = 3)
            SmText(listOf(row.reviewer, cmpApartText(row.rms)).filter { it.isNotBlank() }.joinToString(" · "), color = t.tx2, size = 11.sp, maxLines = 2)
        }
        CmpIconButton(Icons.Rounded.Close, "Take ${row.model} off the graph", onRemove, "Take off the graph", 26)
    }
}

@Composable
internal fun CmpReferenceRow(
    curve: CmpCurve,
    series: CmpSeries?,
    surfaceArgb: Int,
    onToggleHide: () -> Unit,
    onRemove: () -> Unit,
) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().background(t.s2, shape).padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        CmpDot(curve.colour, surfaceArgb, 13, dashed = true)
        Column(Modifier.weight(1f).alpha(if (curve.hidden) 0.5f else 1f)) {
            SmText(series?.label?.takeIf { it.isNotBlank() } ?: curve.title(), weight = FontWeight.SemiBold, size = 12.sp, maxLines = 1)
            val sub = cmpReferenceSubtitle(curve, series)
            if (sub.isNotBlank()) SmText(sub, color = t.tx2, size = 11.sp, maxLines = 1)
        }
        SmButton(
            null, onToggleHide,
            icon = if (curve.hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            contentDescription = if (curve.hidden) "Show reference" else "Hide reference",
        )
        SmButton(null, onRemove, icon = Icons.Rounded.Close, contentDescription = "Remove reference")
    }
}

/** Tilt panel with BOTH sliders AND typed numbers (fixes T3.3 on both Android and Desktop). */
@Composable
internal fun CmpTiltPanel(
    state: CmpState,
    onChange: (key: String, value: Double) -> Unit,
    onReset: () -> Unit,
    compact: Boolean = false,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp)) {
        SmStepHeader(
            "Tilt",
            trailing = { SmButton("Reset", onReset, enabled = state.tilt.active, horizontalPadding = 8.dp) },
        )
        if (!compact) SmText("Preference adjustments for references and target curves", color = t.tx2, size = d.small)
        CMP_TILT_FIELDS.forEach { f ->
            val range = state.tiltRanges[f.key] ?: listOf(-4.0, 4.0)
            val lo = range.getOrElse(0) { -4.0 }
            val hi = range.getOrElse(1) { 4.0 }
            val committed = state.tilt.cmpValue(f.key)
            var drag by remember(f.key) { mutableFloatStateOf(Float.NaN) }
            val shown = if (drag.isNaN()) committed.toFloat() else drag
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                SmText(f.title, Modifier.width(if (compact) 50.dp else 66.dp), size = 12.sp)
                SmSlider(
                    value = shown.coerceIn(lo.toFloat(), hi.toFloat()),
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        if (!drag.isNaN()) onChange(f.key, cmpSnapTilt(drag.toDouble(), f.step, range))
                        drag = Float.NaN
                    },
                    modifier = Modifier.weight(1f),
                    valueRange = lo.toFloat()..hi.toFloat(),
                    origin = 0f,
                    contentDescription = f.title,
                )
                SmRangeField(
                    value = shown.toDouble(),
                    range = lo..hi,
                    onCommit = { onChange(f.key, it) },
                    decimals = f.decimals,
                    unit = f.unit,
                    modifier = Modifier.width(if (compact) 82.dp else 108.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CmpCurveDialog(
    curve: CmpCurve,
    series: CmpSeries?,
    state: CmpState,
    surfaceArgb: Int,
    onDismiss: () -> Unit,
    onColour: (String) -> Unit,
    onOffset: (Double) -> Unit,
    onPin: (Boolean) -> Unit,
    onHide: (Boolean) -> Unit,
    onBaseline: () -> Unit,
    onSetSimilarBase: () -> Unit,
    onUse: (side: String) -> Unit,
    onRemove: () -> Unit,
) {
    val t = LocalSmTokens.current
    val range = state.offsetRange.coerceAtLeast(1.0)
    var offset by remember(curve.id, curve.offsetDb) { mutableFloatStateOf(curve.offsetDb.toFloat()) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
        SmPane(
            Modifier.widthIn(max = 480.dp).fillMaxWidth()
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
            contentPadding = 16.dp, spacing = 10.dp, opaque = true,
        ) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                CmpDot(curve.colour, surfaceArgb, 16, dashed = curve.isTarget)
                Column(Modifier.weight(1f)) {
                    SmText(curve.title(), weight = FontWeight.SemiBold, size = 15.sp, maxLines = 2)
                    val sub = cmpCurveSubtitle(curve)
                    if (sub.isNotBlank()) SmText(sub, color = t.tx2, size = 12.sp)
                }
                SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close curve options")
            }
            cmpImbalanceText(series)?.let { SmText(it, color = t.bad, size = 12.sp, maxLines = 3) }
            SmText("Colour", color = t.tx2, size = 12.sp, weight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (state.palette + curve.colour).filter { it.isNotBlank() }.distinct().forEach { hex ->
                    val argb = cmpParseHexColour(hex) ?: return@forEach
                    val ring = if (hex.equals(curve.colour, ignoreCase = true)) Modifier.border(2.dp, t.tx, CircleShape) else Modifier
                    Box(Modifier.size(28.dp).clip(CircleShape).background(Color(argb)).then(ring).clickable { onColour(hex) })
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                SmText("Level offset", Modifier.weight(1f), size = 12.5.sp, weight = FontWeight.Medium)
                SmRangeField(offset.toDouble(), -range..range, onCommit = { offset = it.toFloat(); onOffset(it) }, decimals = 1, unit = "dB", modifier = Modifier.width(96.dp))
                SmButton("Reset", { offset = 0f; onOffset(0.0) }, enabled = offset != 0f, horizontalPadding = 8.dp)
            }
            SmSlider(
                value = offset.coerceIn(-range.toFloat(), range.toFloat()),
                onValueChange = { offset = it },
                onValueChangeFinished = { onOffset(cmpSnapOffset(offset.toDouble(), range)) },
                modifier = Modifier.fillMaxWidth(),
                valueRange = -range.toFloat()..range.toFloat(),
                origin = 0f,
                contentDescription = "Level offset",
            )
            SmSwitchRow("Pin (kept when cleared)", curve.pinned, onPin)
            SmSwitchRow("Hide from chart", curve.hidden, onHide)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                SmButton(
                    if (state.baselineId == curve.id) "Clear baseline" else "Set as baseline",
                    onBaseline, Modifier.weight(1f),
                )
                if (!curve.isTarget && curve.loaded) {
                    SmButton("Similar base", onSetSimilarBase, Modifier.weight(1f), icon = Icons.Rounded.PushPin)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                SmButton("Use as source", { onUse("source") }, Modifier.weight(1f), enabled = !curve.isTarget && curve.loaded, kind = SmButtonKind.Tonal)
                SmButton("Use as target", { onUse("target") }, Modifier.weight(1f), enabled = curve.loaded, kind = SmButtonKind.Tonal)
            }
            SmButton("Remove from comparison", onRemove, Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete)
        }
        }
    }
}

@Composable
internal fun CmpShareDialog(share: CmpShare?, onImport: (text: String, replace: Boolean) -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val services = LocalPlatformServices.current
    var text by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
        SmPane(
            Modifier.widthIn(max = 520.dp).fillMaxWidth()
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
            contentPadding = 16.dp, spacing = 10.dp, opaque = true,
        ) {
            SmStepHeader("Share comparison", trailing = { SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close") })
            if (share == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = t.acText, strokeWidth = 2.5.dp)
                    SmText("Building share link…")
                }
            } else {
                SmText("SquigMatch code (sm2)", color = t.tx2, size = 12.sp, weight = FontWeight.SemiBold)
                SmField(share.code, {}, Modifier.fillMaxWidth(), enabled = false, mono = true, align = TextAlign.Start)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmButton("Copy code", { services.clipboard.copyText("SquigMatch comparison", share.code) }, kind = SmButtonKind.Tonal, icon = Icons.Rounded.ContentCopy)
                    share.squigLink?.let { link ->
                        SmButton("Copy squig.link", { services.clipboard.copyText("squig.link", link) }, icon = Icons.Rounded.ContentCopy)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
            SmText("Import code or squig.link URL", color = t.tx2, size = 12.sp, weight = FontWeight.SemiBold)
            SmField(text, { text = it }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmButton("Replace", { onImport(text, true) }, enabled = text.isNotBlank(), kind = SmButtonKind.Primary)
                SmButton("Add to list", { onImport(text, false) }, enabled = text.isNotBlank())
            }
        }
        }
    }
}

@Composable
internal fun CmpSetsDialog(
    sets: List<CmpSetRow>,
    onSave: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    var name by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
        SmPane(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 520.dp)
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
            contentPadding = 16.dp, spacing = 10.dp, opaque = true,
        ) {
            SmStepHeader("Saved sets", trailing = { SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close") })
            SmText("Set name", color = t.tx2, size = 12.sp, weight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                SmField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    modifier = Modifier.weight(1f),
                    mono = false,
                    align = TextAlign.Start,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    onEnter = { if (name.isNotBlank()) { onSave(name); name = "" } },
                    label = "Save current comparison as",
                )
                SmButton("Save", { onSave(name); name = "" }, enabled = name.isNotBlank(), kind = SmButtonKind.Primary)
            }
            if (sets.isEmpty()) {
                SmText("No saved sets yet.", color = t.tx2)
            } else {
                LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(sets, key = { it.id }) { set ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(t.s2)
                                .clickable(role = Role.Button) { onOpen(set.id) }
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                SmText(set.name, weight = FontWeight.Medium)
                                SmText(if (set.curves == 1) "1 curve" else "${set.curves} curves", color = t.tx2, size = 11.5.sp)
                            }
                            SmButton(null, { onDelete(set.id) }, icon = Icons.Rounded.Delete, contentDescription = "Delete ${set.name}")
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
fun CmpSetsConfirmDialog(ask: SetsConfirm, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val delete = ask.deleteId != null
    val overLast = ask.openId != null || ask.shareText != null
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(if (delete) "Delete “${ask.name}”?" else if (overLast) "Replace your last comparison?" else "Replace “${ask.name}”?", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                SmText(
                    if (delete) "The saved set is removed. This can't be undone."
                    else if (overLast) "It could not be restored. Opening another one saves over it. This can't be undone."
                    else "The saved set is overwritten with the current comparison. This can't be undone.",
                    color = t.tx2, size = 12.5.sp, maxLines = 4,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton(if (delete) "Delete" else "Replace", onConfirm, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
internal fun CmpTargetDialog(vm: SharedCompareViewModel, targets: List<CurveEntry>?, loading: Boolean, onPick: (CurveEntry) -> Unit, title: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
        SmPane(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 600.dp)
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
            contentPadding = 16.dp, spacing = 10.dp, opaque = true,
        ) {
            SmStepHeader(title, trailing = { SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close") })
            TargetCurveList(
                all = targets.orEmpty(),
                loading = loading,
                onRetry = { vm.loadTargets(force = true) },
                onPick = { onPick(it); onDismiss() },
                horizontalPadding = 0.dp,
            )
        }
        }
    }
}

/** Shared library browser dialog for Compare (gives Windows Compare a browser — fixes T3.4). */
@Composable
internal fun CmpBrowseDialog(
    vm: SharedCompareViewModel,
    kind: String,
    onPick: (BrowseRow) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var scopeKey by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<BrowseResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    val nounPlural = if (kind == "headphone") "headphones" else "IEMs"

    LaunchedEffect(kind, scopeKey, query) {
        loading = true
        result = vm.browse(BrowseFilters(scope = scopeKey, text = query), limit = 150)
        loading = false
    }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
        SmPane(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().heightIn(max = 620.dp)
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismiss(); true } else false },
            contentPadding = 16.dp, spacing = 10.dp, opaque = true,
        ) {
            SmStepHeader("Browse $nounPlural", trailing = { SmButton(null, onDismiss, icon = Icons.Rounded.Close, contentDescription = "Close") })
            SmSegmented(
                listOf("All", "My $nounPlural", "Favourites"),
                when (scopeKey) { "owned" -> 1; "favourites" -> 2; else -> 0 },
                { scopeKey = when (it) { 1 -> "owned"; 2 -> "favourites"; else -> "all" } },
            )
            SmSearchField(query, { query = it }, Modifier.fillMaxWidth(), hint = "Filter $nounPlural by model, brand, reviewer…")
            if (loading) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                    SmText("Loading…", color = t.tx2)
                }
            }
            val rows = result?.rows.orEmpty()
            SmText("${result?.matched ?: 0} matching", color = t.tx2, size = d.small)
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(rows) { row ->
                    Row(
                        Modifier.fillMaxWidth().defaultMinSize(minHeight = d.target).clip(RoundedCornerShape(8.dp)).background(t.s2)
                            .clickable(role = Role.Button) { onPick(row); onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            SmText(row.label.ifBlank { row.model }, maxLines = 1)
                            SmText(listOf(row.reviewer, row.rig, row.variantLabel).filter { it.isNotBlank() }.joinToString(" · "), color = t.tx2, size = d.small, maxLines = 1)
                        }
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = t.tx2)
                    }
                }
            }
        }
        }
    }
}

/**
 * The Find similar choices: the base (large, with Change), the range, the rig policy and the two switches. [action] is
 * placed straight after the range on the phone, so the button is on the first screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindSimilarOptionsPanel(
    ui: SharedCompareUi,
    vm: SharedCompareViewModel,
    surfaceArgb: Int,
    onBrowse: () -> Unit,
    compact: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val state = ui.state
    val eligibleBases = state?.curves.orEmpty().filter { !it.isTarget && it.loaded }
    val baseCurve = eligibleBases.firstOrNull { it.id == ui.similarBaseId } ?: eligibleBases.firstOrNull()
    var choosing by remember { mutableStateOf(false) }
    var moreRanges by remember { mutableStateOf(false) }

    // 0..3 are the four short choices; 4 is every other band and the typed range
    val short = listOf("10k" to "entire", "full" to "entire", "bass" to "band", "mids" to "band")
    val index = short.indexOfFirst { it.first == ui.similarRange && it.second == ui.similarScope }
    val showMore = moreRanges || index < 0
    val labels = listOf("20 Hz – 10 kHz", "Full", "Bass", "Mids", "More")
    val choose = { i: Int ->
        moreRanges = i == 4
        if (i < 4) {
            vm.setSimilarScope(short[i].second)
            vm.setSimilarRange(short[i].first)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)) {
        if (baseCurve == null) {
            SmText("Add a measurement curve to pick a base", color = t.tx2, size = 12.5.sp, maxLines = 2)
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                CmpDot(baseCurve.colour, surfaceArgb, 14)
                Column(Modifier.weight(1f)) {
                    SmText(baseCurve.title(), size = if (compact) 18.sp else 17.sp, weight = FontWeight.SemiBold, maxLines = 3)
                    val from = listOf(baseCurve.reviewer, baseCurve.rig.takeIf { it.isNotBlank() }?.let { "$it rig" }.orEmpty())
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (from.isNotBlank()) SmText(from, color = t.tx2, size = d.small, maxLines = 2)
                }
                Box {
                    SmButton("Change", { choosing = true }, icon = Icons.Rounded.SwapHoriz, horizontalPadding = 8.dp, contentDescription = "Change base")
                    DropdownMenu(choosing, { choosing = false }, containerColor = t.s3) {
                        eligibleBases.forEach { c ->
                            DropdownMenuItem(
                                text = { SmText(c.title(), maxLines = 2) },
                                leadingIcon = { CmpDot(c.colour, surfaceArgb, 12) },
                                trailingIcon = if (c.id == baseCurve.id) ({ Icon(Icons.Rounded.Check, "Chosen", Modifier.size(16.dp), tint = t.acText) }) else null,
                                onClick = { vm.setSimilarBase(c.id); choosing = false },
                            )
                        }
                        DropdownMenuItem(text = { SmText("Browse for another\u2026") }, onClick = { choosing = false; onBrowse() })
                    }
                }
            }
        }

        val range: @Composable () -> Unit = {
            if (compact) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmText("Range", color = t.tx2, size = d.small)
                    SmSegmented(labels, if (showMore) 4 else index, choose)
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    labels.forEachIndexed { i, label ->
                        SmChip(if (i == 4) "More ranges" else label, selected = if (showMore) i == 4 else i == index, onClick = { choose(i) })
                    }
                }
            }
        }
        val rig: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SmText("Rig", color = t.tx2, size = d.small)
                SmSegmented(
                    SIMILAR_RIG_POLICIES.map { it.second },
                    SIMILAR_RIG_POLICIES.indexOfFirst { it.first == ui.similarRigPolicy }.coerceAtLeast(0),
                    { vm.setSimilarRigPolicy(SIMILAR_RIG_POLICIES[it].first) },
                )
            }
        }
        val others: @Composable () -> Unit = {
            if (showMore) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SIMILAR_BAND_RANGES.forEach { (key, label) ->
                        SmChip(label, selected = ui.similarScope == "band" && ui.similarRange == key, onClick = { vm.setSimilarRange(key) })
                    }
                    SmChip("Custom Hz", selected = ui.similarScope == "custom", onClick = { vm.setSimilarScope("custom") })
                }
            }
            if (ui.similarScope == "custom") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmText("From", color = t.tx2, size = d.small)
                    SmRangeField(
                        value = ui.similarCustomLoHz,
                        range = 20.0..19999.0,
                        onCommit = { lo -> vm.setSimilarCustomRange(lo, ui.similarCustomHiHz.coerceAtLeast(lo + 1.0)) },
                        decimals = 0, unit = "Hz", modifier = Modifier.width(104.dp),
                    )
                    SmText("to", color = t.tx2, size = d.small)
                    SmRangeField(
                        value = ui.similarCustomHiHz,
                        range = 21.0..20000.0,
                        onCommit = { hi -> vm.setSimilarCustomRange(ui.similarCustomLoHz.coerceAtMost(hi - 1.0), hi) },
                        decimals = 0, unit = "Hz", modifier = Modifier.width(104.dp),
                    )
                }
            }
        }
        val switches: @Composable () -> Unit = {
            if (compact) {
                CmpSwitch("Treble counts half", ui.similarTrebleHalf, vm::setSimilarTrebleHalf)
                CmpSwitch("Fetch online", ui.similarFetchOnline, vm::setSimilarFetchOnline)
            } else {
                SmSwitchRow("Treble counts half", ui.similarTrebleHalf, vm::setSimilarTrebleHalf)
                SmSwitchRow("Fetch online", ui.similarFetchOnline, vm::setSimilarFetchOnline)
            }
        }

        if (compact) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                range()
                rig()
                switches()
            }
            others()
            action?.invoke()
        } else {
            range()
            others()
            action?.invoke()
            rig()
            Column { switches() }
        }
    }
}

/** A label with its switch right beside it; the pair is one target. */
@Composable
internal fun CmpSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalSmTokens.current
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        SmText(label, color = t.tx2, size = LocalSmDensity.current.small)
        SmSwitch(checked, null)
    }
}

@Composable
internal fun FindSimilarProgressCard(
    progress: SimilarProgressDto,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val scroll = rememberScrollState()
    LaunchedEffect(progress.log.size) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(t.s2)
            .border(1.dp, t.line2, RoundedCornerShape(10.dp)).padding(10.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), color = t.acText, strokeWidth = 2.dp)
            SmText(
                progress.stage.ifBlank { "Working…" },
                Modifier.weight(1f),
                weight = FontWeight.SemiBold,
                size = 12.5.sp,
                maxLines = 2,
            )
            SmButton("Stop", onStop, icon = Icons.Rounded.Stop, horizontalPadding = 8.dp)
        }
        val frac = progress.fraction.toFloat().coerceIn(0f, 1f)
        if (frac > 0.01f) {
            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = t.acText,
                trackColor = t.track,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = t.acText,
                trackColor = t.track,
            )
        }
        if (progress.total > 0 || progress.checked > 0) {
            SmText(
                if (progress.total > 0) "${progress.checked} / ${progress.total}" else "${progress.checked} checked",
                color = t.tx2,
                size = d.small,
                mono = true,
            )
        }
        if (progress.log.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 56.dp, max = 160.dp)
                    .clip(RoundedCornerShape(7.dp)).background(t.s1)
                    .verticalScroll(scroll).padding(horizontal = 8.dp, vertical = 6.dp),
                Arrangement.spacedBy(3.dp),
            ) {
                progress.log.forEach { line ->
                    SmText(line, color = t.tx2, size = 11.sp, mono = true, maxLines = 2)
                }
            }
        }
    }
}
