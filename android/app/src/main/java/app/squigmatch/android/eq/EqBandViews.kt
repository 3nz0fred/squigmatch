package app.squigmatch.android.eq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.key
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.squigmatch.android.chart.logFraction
import app.squigmatch.android.chart.freqAtFraction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.text.font.FontWeight
import app.squigmatch.android.ui.theme.BallValues
import app.squigmatch.android.ui.theme.GlassControlConstants
import app.squigmatch.android.ui.theme.GlassKnobGeometry
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.drawKnobGlassBody
import app.squigmatch.android.ui.theme.drawKnobGlassValue
import app.squigmatch.android.ui.theme.glassBallTextColour
import app.squigmatch.android.ui.theme.glassBadgeHighlight
import app.squigmatch.android.ui.theme.glassBallFillAlpha
import app.squigmatch.android.ui.theme.glassBallRimAlpha
import app.squigmatch.android.ui.theme.glassBallRimWidth
import app.squigmatch.android.ui.theme.glassEdge
import app.squigmatch.android.ui.theme.glassKnobCapBrush
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import app.squigmatch.android.ui.theme.isGlass
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Views of the bands: the value fields and steppers, the knob cards, the faders and the table.

/** The number as the field shows it, e.g. "2000" for Hz, "+5.6" for dB, "0.70" for Q. */
fun formatHz(v: Double): String = "%.0f".format(v)
fun formatDb(v: Double): String = "%+.1f".format(v)
fun formatQ(v: Double): String = "%.2f".format(v)

/** Text as a decimal, accepting a typographic minus and a decimal comma. */
private fun parseNumber(text: String): Double? =
    text.trim().replace('−', '-').replace(',', '.').replace("+", "").toDoubleOrNull()

/** A value field: shows [value] formatted; a typed value is applied on Done or when the field loses focus. */
@Composable
fun NumberField(
    value: Double,
    format: (Double) -> String,
    onCommit: (Double) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    var text by remember(value) { mutableStateOf(format(value)) }
    fun commit() {
        val parsed = parseNumber(text)
        if (parsed != null && parsed != value) onCommit(parsed) else text = format(value)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        label = { Text(label) },
        textStyle = TextStyle(textAlign = TextAlign.Center, fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit() }),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.inputTopEdge(hasFloatingLabel = text.isNotEmpty()).onFocusChanged { if (!it.isFocused) commit() },
    )
}

/** Minus, a value field, plus, and the unit. The steps are the caller's (a ratio for Hz, an offset for dB and Q). */
@Composable
fun Stepper(
    label: String,
    value: Double,
    format: (Double) -> String,
    unit: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMinus) { Icon(Icons.Rounded.Remove, "Decrease $label") }
            NumberField(value, format, onCommit, label = unit, modifier = Modifier.weight(1f))
            IconButton(onClick = onPlus) { Icon(Icons.Rounded.Add, "Increase $label") }
        }
    }
}

/** A numbered circle in the band's colour. */
@Composable
fun BandBadge(index: Int, enabled: Boolean, diameter: Dp = 28.dp) {
    val argb = bandColourAt(index)
    val colour = Color(argb)
    val base = Modifier.size(diameter)
    val style = LocalStyle.current
    val glass = style.glass
    if (style.isGlass && glass != null) {
        GlassBandBadge(index, enabled, diameter, colour, !style.dark, glass.ball)
        return
    }
    Box(
        if (enabled) base.background(colour, CircleShape) else base.border(1.5.dp, colour, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "${index + 1}",
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) Color(inkForArgb(argb)) else colour,
        )
    }
}

/** The Glass badge: a tinted glass bead (the band colour at the ball fill alpha, a rim, a small highlight) and the bold number. */
@Composable
private fun GlassBandBadge(index: Int, enabled: Boolean, diameter: Dp, colour: Color, light: Boolean, v: BallValues) {
    val text = glassBallTextColour(light, enabled, colour, MaterialTheme.colorScheme.onSurface)
    Box(
        Modifier.size(diameter).drawWithCache {
            val inset = GlassControlConstants.BADGE_INSET_PX * density
            val r = (size.minDimension - 2 * inset) / 2f
            val centre = Offset(size.width / 2f, size.height / 2f)
            val rim = glassEdge(light, glassBallRimAlpha(light, v))
            val fill = colour.copy(alpha = glassBallFillAlpha(enabled, v))
            val rimColour = if (enabled) rim else colour.copy(alpha = glassBallRimAlpha(light, v))
            val (hx, hy, hr) = glassBadgeHighlight(size.minDimension, inset, v)
            val shine = Color.White.copy(alpha = v.highlightAlpha.toFloat())
            onDrawBehind {
                drawCircle(fill, r, centre)
                drawCircle(rimColour, r, centre, style = Stroke(glassBallRimWidth(false, v, density)))
                if (enabled) drawCircle(shine, hr, Offset(hx, hy))
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Text("${index + 1}", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = text)
    }
}

// ---- knob

private const val KNOB_START = 135f
private const val KNOB_SWEEP = 270f

private fun mix(a: Color, b: Color, t: Float): Color = androidx.compose.ui.graphics.lerp(a, b, t)

/**
 * A raised rotary knob (the desktop editor's look): soft drop shadow, a recessed well with the value track
 * in it, a body lit from the top left with a bevel and a glossy highlight, then the value arc in [colour]
 * with a glow and a pointer with a lit dot. [fraction] is its position (0 at the left-bottom stop, 1 at the
 * right). [bipolar] draws the arc from the centre (0 dB) rather than from the start. Dragging up or down
 * calls [onDelta] with the sideways movement in pixels (right is more) once a deliberate sideways drag is
 * recognised (vertical swipes scroll the list instead); double-tap calls [onReset].
 *
 * Two layers: the static body is drawn once per size and theme (drawWithCache, it reads no state), so a drag
 * only redraws the thin top layer with the arc and the pointer.
 */
@Composable
fun Knob(
    fraction: Float,
    colour: Color,
    bipolar: Boolean,
    diameter: Dp,
    onBegin: () -> Unit,
    onDelta: (Float) -> Unit,
    onEnd: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val light = scheme.background.luminance() > 0.5f
    val base = scheme.surfaceContainerHighest
    val ink = scheme.onSurface
    val style = LocalStyle.current
    val glassKnob = if (style.isGlass) style.glass?.knob else null
    val glassLight = !style.dark
    val begin by rememberUpdatedState(onBegin)
    val delta by rememberUpdatedState(onDelta)
    val end by rememberUpdatedState(onEnd)
    val reset by rememberUpdatedState(onReset)
    val position = rememberUpdatedState(fraction)
    var dragging by remember { mutableStateOf(false) }
    Box(
        modifier
            .size(diameter)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { reset() })
            }
            .pointerInput(Unit) {
                // Deliberate gesture only: undecided until past the slop, a knob only when mostly sideways
                // (see knobIntent); anything else is left alone so the list scrolls.
                val slop = KNOB_SLOP.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dx = 0f
                    var dy = 0f
                    var intent = KnobIntent.Undecided
                    var last = down.position
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (intent == KnobIntent.Scroll || change.isConsumed && intent == KnobIntent.Undecided) {
                            intent = KnobIntent.Scroll
                            break
                        }
                        val step = change.position - last
                        last = change.position
                        dx += step.x
                        dy += step.y
                        if (intent == KnobIntent.Undecided) {
                            intent = knobIntent(dx, dy, slop)
                            if (intent == KnobIntent.Scroll) break
                            if (intent == KnobIntent.Adjust) {
                                dragging = true
                                begin()
                                delta(dx)          // the movement that decided it counts
                            }
                        } else {
                            delta(step.x)
                        }
                        if (intent == KnobIntent.Adjust) change.consume()
                    }
                    if (intent == KnobIntent.Adjust) { dragging = false; end() }
                }
            },
    ) {
        // static layer: shadow, well, groove, body, bevel, face, gloss
        Box(
            Modifier.fillMaxSize().drawWithCache {
                if (glassKnob != null) {
                    val gg = GlassKnobGeometry(size.minDimension, density, glassKnob)
                    val cap = glassKnobCapBrush(gg, glassKnob)
                    return@drawWithCache onDrawBehind { drawKnobGlassBody(gg, cap, glassLight, glassKnob) }
                }
                val g = KnobGeometry(size.minDimension)
                onDrawBehind { drawKnobBody(g, light, base, ink) }
            },
        )
        // dynamic layer: the value arc (with its glow) and the pointer
        Box(
            Modifier.fillMaxSize().drawWithCache {
                if (glassKnob != null) {
                    val gg = GlassKnobGeometry(size.minDimension, density, glassKnob)
                    return@drawWithCache onDrawBehind {
                        drawKnobGlassValue(gg, position.value.coerceIn(0f, 1f), bipolar, colour, if (glassLight) ink else Color.White, dragging, glassKnob)
                    }
                }
                val g = KnobGeometry(size.minDimension)
                onDrawBehind {
                    val f = position.value.coerceIn(0f, 1f)
                    drawKnobValue(g, f, bipolar, colour, ink, dragging)
                }
            },
        )
    }
}

private class KnobGeometry(val s: Float) {
    val c = s / 2f
    val m = maxOf(4f, s * 0.075f)               // room for the glow and the shadow
    val w = maxOf(3.4f, s * 0.07f)              // the track and arc width
    val rArc = s / 2f - m - w / 2f
    val rBody = rArc - w / 2f - maxOf(2f, s * 0.04f)
    val rWell = rArc + w / 2f + 1.5f
    val arcTopLeft = Offset(c - rArc, c - rArc)
    val arcSize = Size(2 * rArc, 2 * rArc)
}

private fun DrawScope.drawKnobBody(g: KnobGeometry, light: Boolean, base: Color, ink: Color) {
    val s = g.s
    val c = g.c
    val centre = Offset(c, c)
    val rb = g.rBody
    val black = Color.Black
    val white = Color.White
    // the plate: a soft shadow, then a recessed well the track runs in
    for (k in 6 downTo 1) {
        drawCircle(black.copy(alpha = if (light) 0.035f else 0.09f), g.rWell + k * s * 0.008f, Offset(c, c + s * 0.03f))
    }
    drawCircle(
        Brush.verticalGradient(
            listOf(black.copy(alpha = if (light) 0.10f else 0.55f), black.copy(alpha = if (light) 0.02f else 0.18f)),
            startY = c - g.rWell, endY = c + g.rWell,
        ),
        g.rWell, centre,
    )
    // the lower edge of the well catches light
    drawCircle(
        Brush.verticalGradient(
            listOf(Color.Transparent, if (light) white.copy(alpha = 0.9f) else ink.copy(alpha = 0.14f)),
            startY = c - g.rWell, endY = c + g.rWell,
        ),
        g.rWell, centre, style = Stroke(1f),
    )
    // the groove of the track
    drawArc(
        black.copy(alpha = if (light) 0.11f else 0.5f), KNOB_START, KNOB_SWEEP, false,
        g.arcTopLeft, g.arcSize, style = Stroke(g.w, cap = StrokeCap.Round),
    )
    // the body: its own shadow, then a radial gradient lit from the top left
    for (k in 7 downTo 1) {
        drawCircle(black.copy(alpha = if (light) 0.05f else 0.15f), rb + k * s * 0.0075f, Offset(c, c + s * 0.028f))
    }
    val bodyColours = if (light) {
        listOf(Color(0xFFFFFFFF), Color(0xFFF1F1F5), Color(0xFFC9C9D0))
    } else {
        listOf(mix(base, white, 0.30f), mix(base, white, 0.08f), mix(base, black, 0.7f))
    }
    drawCircle(
        Brush.radialGradient(
            0f to bodyColours[0], 0.45f to bodyColours[1], 1f to bodyColours[2],
            center = Offset(c - rb * 0.38f, c - rb * 0.5f), radius = rb * 1.75f,
        ),
        rb, centre,
    )
    // the rim: bright top left, dark bottom right
    drawCircle(
        Brush.linearGradient(
            listOf(white.copy(alpha = if (light) 1f else 0.5f), white.copy(alpha = 0f), black.copy(alpha = if (light) 0.28f else 0.6f)),
            start = Offset(c - rb, c - rb), end = Offset(c + rb, c + rb),
        ),
        rb - 0.6f, centre, style = Stroke(maxOf(1.2f, s * 0.018f)),
    )
    // a slightly dished face inside the rim
    val rf = rb * 0.8f
    drawCircle(
        Brush.linearGradient(
            listOf(black.copy(alpha = if (light) 0.06f else 0.14f), white.copy(alpha = if (light) 0.7f else 0.08f)),
            start = Offset(c - rf, c - rf), end = Offset(c + rf, c + rf),
        ),
        rf, centre,
    )
    drawCircle(
        Brush.linearGradient(
            listOf(black.copy(alpha = if (light) 0.18f else 0.5f), white.copy(alpha = if (light) 0.9f else 0.16f)),
            start = Offset(c - rf, c - rf), end = Offset(c + rf, c + rf),
        ),
        rf, centre, style = Stroke(1f),
    )
    // the gloss: a soft light patch at the top left
    drawCircle(
        Brush.radialGradient(
            listOf(white.copy(alpha = if (light) 0.85f else 0.30f), white.copy(alpha = 0f)),
            center = Offset(c - rb * 0.34f, c - rb * 0.46f), radius = rb * 0.62f,
        ),
        rb * 0.62f, Offset(c - rb * 0.34f, c - rb * 0.46f),
    )
}

private fun DrawScope.drawKnobValue(g: KnobGeometry, f: Float, bipolar: Boolean, colour: Color, ink: Color, dragging: Boolean) {
    val from = if (bipolar) KNOB_START + KNOB_SWEEP / 2f else KNOB_START
    val to = KNOB_START + KNOB_SWEEP * f
    if (abs(to - from) > 0.5f) {
        val start = minOf(from, to)
        val sweep = abs(to - from)
        // the glow: wider, fainter strokes under the arc (stronger while turning)
        drawArc(colour.copy(alpha = if (dragging) 0.20f else 0.10f), start, sweep, false, g.arcTopLeft, g.arcSize, style = Stroke(g.w * 2.6f, cap = StrokeCap.Round))
        drawArc(colour.copy(alpha = if (dragging) 0.40f else 0.22f), start, sweep, false, g.arcTopLeft, g.arcSize, style = Stroke(g.w * 1.6f, cap = StrokeCap.Round))
        drawArc(colour, start, sweep, false, g.arcTopLeft, g.arcSize, style = Stroke(g.w, cap = StrokeCap.Round))
    }
    val angle = Math.toRadians(to.toDouble())
    val cos = kotlin.math.cos(angle).toFloat()
    val sin = kotlin.math.sin(angle).toFloat()
    val centre = Offset(g.c, g.c)
    val inner = Offset(g.c + g.rBody * 0.18f * cos, g.c + g.rBody * 0.18f * sin)
    val tip = Offset(g.c + g.rBody * 0.70f * cos, g.c + g.rBody * 0.70f * sin)
    drawLine(Color.Black.copy(alpha = 0.25f), inner + Offset(0f, 1.2f), tip + Offset(0f, 1.2f), strokeWidth = g.w * 0.62f, cap = StrokeCap.Round)
    drawLine(ink.copy(alpha = 0.85f), inner, tip, strokeWidth = g.w * 0.5f, cap = StrokeCap.Round)
    // the lit dot at the tip
    drawCircle(colour.copy(alpha = if (dragging) 0.55f else 0.32f), g.w * 1.25f, tip)
    drawCircle(colour, g.w * 0.62f, tip)
    drawCircle(Color.White.copy(alpha = 0.8f), g.w * 0.22f, tip + Offset(-g.w * 0.16f, -g.w * 0.16f))
    // keep the centre reference used (pointer pivot): a tiny cap
    drawCircle(ink.copy(alpha = 0.35f), g.w * 0.3f, centre)
}

/** A knob's fraction on a log scale between [lo] and [hi]. */
private fun logFrac(v: Double, lo: Double, hi: Double): Float =
    (ln(v / lo) / ln(hi / lo)).toFloat().coerceIn(0f, 1f)

// ---- knob cards

/** How far a touch on a knob must move before it is decided: knob drag or list scroll. */
val KNOB_SLOP = 14.dp
private val CARD_MIN_WIDTH = 330.dp
private val CARD_GAP = 10.dp
private const val CARD_MAX_COLUMNS = 6

/**
 * The band cards share the full width: as many columns as fit (at least 2, so a phone shows two side by side;
 * a tablet or landscape shows more), every card the same width, the last row padded so cards keep their size.
 */
@Composable
fun KnobBandGrid(eq: EqState, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = ((maxWidth + CARD_GAP) / (CARD_MIN_WIDTH + CARD_GAP)).toInt().coerceIn(1, CARD_MAX_COLUMNS)
        val rows = (eq.bands.size + columns - 1) / columns
        Column(verticalArrangement = Arrangement.spacedBy(CARD_GAP)) {
            for (row in 0 until rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                    for (col in 0 until columns) {
                        val i = row * columns + col
                        val band = eq.bands.getOrNull(i)
                        key(i) {
                            if (band != null) {
                                KnobBandCard(i, band, selected = i == eq.selected, vm = vm, modifier = Modifier.weight(1f))
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The knob size in the dense view; also the smallest touch target of any control in it. */
private val KNOB_SIZE = 48.dp

/**
 * One band as a compact raised row: badge and shape on the left, then the gain, frequency and Q knobs (48 dp,
 * values under them) and a menu with Bypass, Reset and Delete. The selected row gets a coloured outline and
 * glow. It recomposes only when its own band (or its selected flag) changes.
 */
@Composable
fun KnobBandCard(index: Int, band: EqBand, selected: Boolean, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    val colour = Color(bandColourAt(index))
    val scheme = MaterialTheme.colorScheme
    val light = scheme.background.luminance() > 0.5f
    val shape = RoundedCornerShape(16.dp)
    val top = mix(scheme.surfaceContainerHigh, Color.White, if (light) 0.5f else 0.07f)
    val bottom = mix(scheme.surfaceContainerHigh, Color.Black, if (light) 0.04f else 0.18f)
    val shadowColour = if (selected) colour else Color.Black
    val flat = band.gain == 0.0 && band.q == 1.0
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier
            .shadow(
                elevation = if (selected) 8.dp else if (light) 2.dp else 4.dp,
                shape = shape,
                ambientColor = shadowColour,
                spotColor = shadowColour,
            )
            .clip(shape)
            .background(Brush.verticalGradient(listOf(top, bottom)))
            .border(
                width = if (selected) 2.dp else 1.dp,
                brush = if (selected) {
                    Brush.verticalGradient(listOf(colour, colour.copy(alpha = 0.55f)))
                } else {
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = if (light) 0.9f else 0.16f), Color.Transparent))
                },
                shape = shape,
            )
            .clickable { vm.select(index) },
    ) {
        Row(
            Modifier.padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BandBadge(index, band.enabled, diameter = 24.dp)
                ShapeChip(band.type, Modifier.fillMaxWidth()) { type -> vm.edit(index) { it.copy(type = type) } }
            }
            KnobColumn("Gain") {
                Knob(
                    fraction = ((band.gain + GAIN_LIMIT) / (2 * GAIN_LIMIT)).toFloat(),
                    colour = colour, bipolar = true, diameter = KNOB_SIZE,
                    onBegin = { vm.select(index); vm.beginEdit() },
                    onDelta = { d -> vm.edit(index) { it.copy(gain = (it.gain + d * 0.1).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
                    onEnd = vm::endEdit,
                    onReset = { vm.edit(index) { it.copy(gain = 0.0) } },
                )
                Text(formatDb(band.gain), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            KnobColumn("Hz") {
                Knob(
                    fraction = logFrac(band.fc, FC_MIN, FC_MAX), colour = colour, bipolar = false, diameter = KNOB_SIZE,
                    onBegin = { vm.select(index); vm.beginEdit() },
                    onDelta = { d -> vm.edit(index) { it.copy(fc = (it.fc * 2.0.pow(d / 60.0)).coerceIn(FC_MIN, FC_MAX)) } },
                    onEnd = vm::endEdit,
                    onReset = { vm.edit(index) { it.copy(fc = 1000.0) } },
                )
                Text(formatHz(band.fc), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            KnobColumn("Q") {
                Knob(
                    fraction = logFrac(band.q, Q_MIN, Q_MAX), colour = colour, bipolar = false, diameter = KNOB_SIZE,
                    onBegin = { vm.select(index); vm.beginEdit() },
                    onDelta = { d -> vm.edit(index) { it.copy(q = (it.q * 2.0.pow(d / 50.0)).coerceIn(Q_MIN, Q_MAX)) } },
                    onEnd = vm::endEdit,
                    onReset = { vm.edit(index) { it.copy(q = 1.0) } },
                )
                Text(formatQ(band.q), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        Icons.Rounded.MoreVert, "More for band ${index + 1}", Modifier.size(22.dp),
                        tint = if (band.enabled) scheme.onSurface else colour,
                    )
                }
                DropdownMenu(
                    containerColor = glassTint(MenuDefaults.containerColor),
                    expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (band.enabled) "Bypass band" else "Turn band on") },
                        leadingIcon = { Icon(Icons.Rounded.PowerSettingsNew, null, tint = colour) },
                        onClick = { menu = false; vm.toggleBypass(index) },
                    )
                    DropdownMenuItem(
                        text = { Text("Reset to 0 dB, Q 1.0") },
                        enabled = !flat,
                        leadingIcon = { Icon(Icons.Rounded.RestartAlt, null) },
                        onClick = { menu = false; vm.resetBand(index) },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete band") },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        onClick = { menu = false; vm.remove(index) },
                    )
                }
            }
        }
    }
}

/** A small caption over a knob and its value. */
@Composable
private fun KnobColumn(caption: String, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** The shape as a small pill that opens a menu (fits a narrow card). */
@Composable
private fun ShapeChip(type: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(
            onClick = { open = true },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
        ) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(shapeName(type), style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp))
            }
        }
        DropdownMenu(
            containerColor = glassTint(MenuDefaults.containerColor),
            expanded = open, onDismissRequest = { open = false }) {
            BAND_TYPES.forEach { t ->
                DropdownMenuItem(text = { Text(shapeName(t)) }, onClick = { onSelect(t); open = false })
            }
        }
    }
}

/** The band shapes as a compact dropdown. */
@Composable
fun ShapeDropdown(type: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = shapeName(type),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Shape") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = true).clickable { open = true },
        )
        DropdownMenu(
            containerColor = glassTint(MenuDefaults.containerColor),
            expanded = open, onDismissRequest = { open = false }) {
            BAND_TYPES.forEach { t ->
                DropdownMenuItem(
                    text = { Text(shapeName(t)) },
                    onClick = { onSelect(t); open = false },
                )
            }
        }
    }
}

// ---- faders

/** Vertical gain faders side by side, one per band, scrolled sideways when there are many. */
@Composable
fun FaderRow(eq: EqState, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        eq.bands.forEachIndexed { i, band -> FaderStrip(i, band, vm) }
    }
}

@Composable
private fun FaderStrip(index: Int, band: EqBand, vm: EqEditorViewModel) {
    val colour = Color(bandColourAt(index))
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val zero = MaterialTheme.colorScheme.outlineVariant
    val height = 200.dp
    Column(
        Modifier.width(64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BandBadge(index, band.enabled, diameter = 24.dp)
        Text(formatDb(band.gain), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
        var heightPx by remember { mutableStateOf(1f) }
        Canvas(
            Modifier
                .fillMaxWidth()          // the whole strip takes touches, not just the thin track
                .height(height)
                .onFaderSize { heightPx = it }
                .pointerInput(index) {
                    detectTapGestures(
                        onTap = { pos ->      // a tap anywhere on the strip moves the thumb there
                            vm.beginEdit()
                            vm.edit(index) { it.copy(gain = gainAtRow(pos.y, heightPx)) }
                            vm.endEdit()
                        },
                        onDoubleTap = { vm.edit(index) { it.copy(gain = 0.0) } },
                    )
                }
                .pointerInput(index) {
                    detectDragGestures(
                        onDragStart = { vm.beginEdit() },
                        onDragEnd = { vm.endEdit() },
                        onDragCancel = { vm.endEdit() },
                    ) { change, _ ->
                        change.consume()
                        val g = gainAtRow(change.position.y, heightPx)
                        vm.edit(index) { it.copy(gain = g) }
                    }
                },
        ) {
            val x = size.width / 2f
            drawLine(track, Offset(x, 0f), Offset(x, size.height), strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
            val zeroY = size.height / 2f
            drawLine(zero, Offset(x - 12.dp.toPx(), zeroY), Offset(x + 12.dp.toPx(), zeroY), strokeWidth = 1.5.dp.toPx())
            val thumbY = rowAtGain(band.gain.toFloat(), size.height)
            drawLine(
                colour, Offset(x, zeroY), Offset(x, thumbY),
                strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round,
            )
            drawCircle(colour, radius = 9.dp.toPx(), center = Offset(x, thumbY))
        }
        Text(
            if (band.fc >= 1000) "%.1fk".format(band.fc / 1000) else formatHz(band.fc),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun gainAtRow(y: Float, height: Float): Double {
    val fraction = (y / height).coerceIn(0f, 1f)
    return (GAIN_LIMIT - fraction * 2 * GAIN_LIMIT)
}

private fun rowAtGain(gain: Float, height: Float): Float =
    (GAIN_LIMIT.toFloat() - gain) / (2 * GAIN_LIMIT.toFloat()) * height

/** Reports a view's height in pixels. */
private fun Modifier.onFaderSize(onSize: (Float) -> Unit): Modifier =
    this.onSizeChanged { onSize(it.height.toFloat()) }

// ---- table

/** The bands as rows: number, shape, frequency, gain, Q, bypass, delete. Scrolls sideways on a narrow screen. */
@Composable
fun BandTable(eq: EqState, vm: EqEditorViewModel, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HeaderCell("#", 28.dp)
            HeaderCell("Shape", 130.dp)
            HeaderCell("Hz", 92.dp)
            HeaderCell("Gain dB", 92.dp)
            HeaderCell("Q", 84.dp)
            HeaderCell("On", 44.dp)
            HeaderCell("", 44.dp)
        }
        eq.bands.forEachIndexed { i, band ->
            Row(
                Modifier.height(64.dp).background(
                    if (i == eq.selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f) else Color.Transparent,
                ).clickable { vm.select(i) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { BandBadge(i, band.enabled, diameter = 24.dp) }
                Box(Modifier.width(130.dp).padding(end = 6.dp)) { ShapeDropdown(band.type) { t -> vm.edit(i) { it.copy(type = t) } } }
                NumberField(band.fc, ::formatHz, { v -> vm.edit(i) { it.copy(fc = v) } }, "Hz", Modifier.width(92.dp).padding(end = 6.dp))
                NumberField(band.gain, ::formatDb, { v -> vm.edit(i) { it.copy(gain = v) } }, "dB", Modifier.width(92.dp).padding(end = 6.dp))
                NumberField(band.q, ::formatQ, { v -> vm.edit(i) { it.copy(q = v) } }, "Q", Modifier.width(84.dp).padding(end = 6.dp))
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    Checkbox(checked = band.enabled, onCheckedChange = { vm.toggleBypass(i) })
                }
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = { vm.remove(i) }) { Icon(Icons.Rounded.Delete, "Delete band ${i + 1}") }
                }
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, width: Dp) {
    Box(Modifier.width(width).padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
