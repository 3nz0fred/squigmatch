package app.squigmatch.android.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Glass control values that are literals in the PC app's painters (the rest come from styles.json via
 * [GlassValues]). Each mirrors the Python line named; GlassControlsTest reads those files and fails if a literal
 * there changes. Python "px" are drawn as dp.
 */
object GlassControlConstants {
    // widgets.py: _glass_thumb (lines 56-66)
    const val THUMB_SHADOW_ALPHA = 55f / 255f            // QColor(0, 0, 0, 55)
    const val THUMB_SHADOW_MIN_OFFSET = 1.5f             // max(1.5, r * 0.3)
    const val THUMB_SHADOW_OFFSET_FACTOR = 0.3f
    const val THUMB_TOP_ALPHA = 217f / 255f              // QColor(255, 255, 255, 217 if enabled else 120)
    const val THUMB_TOP_ALPHA_DISABLED = 120f / 255f
    const val THUMB_BOTTOM_ALPHA = 89f / 255f            // QColor(255, 255, 255, 89 if enabled else 50)
    const val THUMB_BOTTOM_ALPHA_DISABLED = 50f / 255f
    const val THUMB_RIM_ALPHA_DARK = 0.9f                // glass_edge(0.9 if style.THEME != "light" else 0.45)
    const val THUMB_RIM_ALPHA_LIGHT = 0.45f
    const val THUMB_RIM_PX = 1.0f                        // QPen(..., 1.0)

    // widgets.py: Switch (TRACK_W, TRACK_H = 38, 22) and Switch._paint_glass (lines 127-141)
    const val SWITCH_TRACK_H = 22f
    const val SWITCH_INSET = 2f                          // x = left + 2 + t * (TRACK_W - d - 4); d = TRACK_H - 4
    const val SWITCH_ON_ALPHA = 0.9f                     // (0.9 if enabled else 0.4) * t
    const val SWITCH_ON_ALPHA_DISABLED = 0.4f
    const val SWITCH_EDGE_ALPHA = 0.35f                  // glass_edge(0.35 if enabled else 0.18)
    const val SWITCH_EDGE_ALPHA_DISABLED = 0.18f
    const val SWITCH_FILL_ALPHA = 0.22f                  // glass_edge((0.22 if enabled else 0.1) * (1 - t * 0.5))
    const val SWITCH_FILL_ALPHA_DISABLED = 0.1f
    const val SWITCH_FILL_ON_FACTOR = 0.5f
    const val SWITCH_EDGE_PX = 1.0f
    const val SWITCH_DURATION_MS = 160                   // QPropertyAnimation duration; OutCubic

    // style.py: _DARK / _LIGHT "GREEN"
    val GREEN_DARK = Color(0xFF30D158)
    val GREEN_LIGHT = Color(0xFF34C759)

    // widgets.py: GrabSlider (THUMB = 10, TRACK = 6) and GrabSlider._paint_glass (lines 381-410)
    const val SLIDER_THUMB_RADIUS = 10f
    const val SLIDER_TRACK = 6f
    const val SLIDER_PRESSED_GROW = 2f                   // THUMB + (2 if self.isSliderDown() else 0)
    const val SLIDER_FILL_ALPHA = 0.9f                   // colour.setAlphaF(0.9 if enabled else 0.35)
    const val SLIDER_FILL_ALPHA_DISABLED = 0.35f
    const val SLIDER_TRACK_EDGE_ALPHA = 0.35f            // glass_edge(0.35) rim
    const val SLIDER_TRACK_FILL_ALPHA = 0.22f            // glass_edge(0.22) fill
    const val SLIDER_TRACK_EDGE_PX = 1.0f

    // eq_editor.py: the ball shine symbol (line 119) and the rim and size in EqGraph.update (lines 331-336)
    const val BALL_SHINE_X = -0.17f                      // addEllipse(QPointF(-0.17, -0.2), 0.12, 0.12) in a -0.5..0.5 square
    const val BALL_SHINE_Y = -0.2f
    const val BALL_SHINE_RADIUS = 0.12f
    const val BALL_SELECTED_RIM_FACTOR = 1.5f            // rim * (1.5 if i == self._selected else 1.0)

    // eq_editor.py: Knob._paint_glass cap rim floor, max(1.0, cap_rim_px * k) (line 591)
    const val KNOB_CAP_RIM_MIN_PX = 1.0f

    // eq_editor.py: Badge._paint_glass, QRectF(self.rect()).adjusted(1, 1, -1, -1) (line 740)
    const val BADGE_INSET_PX = 1.0f
}

/** The Glass rim / track colour: white on the dark family, black (INK) on the light one, at [alpha] (widgets.py glass_edge). */
fun glassEdge(light: Boolean, alpha: Float): Color =
    (if (light) Color.Black else Color.White).copy(alpha = alpha.coerceIn(0f, 1f))

/** The Switch "on" green of the family (style.py GREEN). */
fun glassGreen(light: Boolean): Color = if (light) GlassControlConstants.GREEN_LIGHT else GlassControlConstants.GREEN_DARK

// ---- knob

/** Compose angle (degrees clockwise from east) of the knob's start: styles.json arc_start_deg is counter-clockwise (225 = bottom left). */
fun knobStartAngle(v: KnobValues): Float = (((-v.arcStartDeg) % 360.0 + 360.0) % 360.0).toFloat()

/**
 * The value arc of a knob at [f] (0..1) as a Compose [start, sweep] in degrees (sweep >= 0): from the default
 * (the centre when [bipolar], the start otherwise) to the value, on the 270 degree scale of styles.json.
 */
fun knobArcSweep(f: Float, bipolar: Boolean, v: KnobValues): Pair<Float, Float> {
    val sweep = v.arcSweepDeg.toFloat()
    val from = if (bipolar) sweep / 2f else 0f
    val to = sweep * f.coerceIn(0f, 1f)
    return Pair(knobStartAngle(v) + min(from, to), abs(to - from))
}

/** The pointer's Compose angle (degrees) at [f]. */
fun knobPointerAngle(f: Float, v: KnobValues): Float = knobStartAngle(v) + v.arcSweepDeg.toFloat() * f.coerceIn(0f, 1f)

/**
 * The geometry of the Glass knob drawn in an [s] px square, scaled from the 120 px design square. [px] is the size of
 * one dp in pixels: the floors (arc_min_px and so on) are in dp.
 */
class GlassKnobGeometry(val s: Float, px: Float, v: KnobValues) {
    val c = s / 2f
    val k = s / v.designPx.toFloat()
    val w = max(v.arcMinPx.toFloat() * px, v.arcWidthPx.toFloat() * k)
    val rArc = v.arcRadius.toFloat() * k
    val rCap = v.capRadius.toFloat() * k
    val capRim = max(GlassControlConstants.KNOB_CAP_RIM_MIN_PX * px, v.capRimPx.toFloat() * k)
    val arcTopLeft = Offset(c - rArc, c - rArc)
    val arcSize = Size(2 * rArc, 2 * rArc)
    val highlightCentre = Offset(c, c + v.highlightDy.toFloat() * k)
    val highlightTopLeft = Offset(highlightCentre.x - v.highlightRx.toFloat() * k, highlightCentre.y - v.highlightRy.toFloat() * k)
    val highlightSize = Size(2 * v.highlightRx.toFloat() * k, 2 * v.highlightRy.toFloat() * k)
    val pointerRadius = v.pointerRadius.toFloat() * k
    val pointerDot = max(v.pointerDotMinPx.toFloat() * px, v.pointerDotPx.toFloat() * k)
}

/** The cap's white gradient, bright on top; it depends only on the geometry, so it is built once per size. */
fun glassKnobCapBrush(g: GlassKnobGeometry, v: KnobValues): Brush = Brush.verticalGradient(
    0f to Color.White.copy(alpha = v.capTopAlpha.toFloat()), 1f to Color.White.copy(alpha = v.capBottomAlpha.toFloat()),
    startY = g.c - g.rCap, endY = g.c + g.rCap,
)

/** The track ring's alpha (fainter on the light family). */
fun glassKnobTrackAlpha(light: Boolean, v: KnobValues): Float =
    (v.trackAlpha * (if (light) v.trackLightFactor else 1.0)).toFloat()

/** The static part of the Glass knob: the track ring, the glass cap with its rim, and the soft highlight. */
fun DrawScope.drawKnobGlassBody(g: GlassKnobGeometry, cap: Brush, light: Boolean, v: KnobValues) {
    drawArc(
        glassEdge(light, glassKnobTrackAlpha(light, v)), knobStartAngle(v), v.arcSweepDeg.toFloat(), false,
        g.arcTopLeft, g.arcSize, style = Stroke(g.w, cap = StrokeCap.Round),
    )
    val centre = Offset(g.c, g.c)
    drawCircle(cap, g.rCap, centre)
    drawCircle(
        glassEdge(light, (if (light) v.capRimAlphaLight else v.capRimAlphaDark).toFloat()), g.rCap, centre,
        style = Stroke(g.capRim),
    )
    drawOval(Color.White.copy(alpha = v.highlightAlpha.toFloat()), g.highlightTopLeft, g.highlightSize)
}

/** The moving part of the Glass knob: the value arc in [accent], the press overlay, and the pointer dot. */
fun DrawScope.drawKnobGlassValue(
    g: GlassKnobGeometry, f: Float, bipolar: Boolean, accent: Color, pointer: Color, dragging: Boolean, v: KnobValues,
) {
    val (start, sweep) = knobArcSweep(f, bipolar, v)
    if (sweep > 0f) drawArc(accent, start, sweep, false, g.arcTopLeft, g.arcSize, style = Stroke(g.w, cap = StrokeCap.Round))
    val centre = Offset(g.c, g.c)
    if (dragging) drawCircle(Color.White.copy(alpha = v.dragAlpha.toFloat()), g.rCap, centre)
    val angle = Math.toRadians(knobPointerAngle(f, v).toDouble())
    val tip = Offset(g.c + g.pointerRadius * cos(angle).toFloat(), g.c + g.pointerRadius * sin(angle).toFloat())
    drawCircle(pointer, g.pointerDot, tip)
}

// ---- thumb (switch and slider)

/** The thumb's white gradient from [top] to [bottom] y, bright on top. */
fun glassThumbBrush(top: Float, bottom: Float, enabled: Boolean): Brush = Brush.verticalGradient(
    0f to Color.White.copy(alpha = if (enabled) GlassControlConstants.THUMB_TOP_ALPHA else GlassControlConstants.THUMB_TOP_ALPHA_DISABLED),
    1f to Color.White.copy(alpha = if (enabled) GlassControlConstants.THUMB_BOTTOM_ALPHA else GlassControlConstants.THUMB_BOTTOM_ALPHA_DISABLED),
    startY = top, endY = bottom,
)

/** The rim alpha of a thumb. */
fun glassThumbRimAlpha(light: Boolean): Float =
    if (light) GlassControlConstants.THUMB_RIM_ALPHA_LIGHT else GlassControlConstants.THUMB_RIM_ALPHA_DARK

/** A round glass bead: a soft shadow, the white gradient [brush] (bright on top; from [DrawScope.glassThumbBrush] at this centre's y +- r), a rim. */
fun DrawScope.drawGlassThumb(centre: Offset, r: Float, brush: Brush, light: Boolean, px: Float) {
    val shadowDy = max(GlassControlConstants.THUMB_SHADOW_MIN_OFFSET * px, r * GlassControlConstants.THUMB_SHADOW_OFFSET_FACTOR)
    drawCircle(Color.Black.copy(alpha = GlassControlConstants.THUMB_SHADOW_ALPHA), r, Offset(centre.x, centre.y + shadowDy))
    drawCircle(brush, r, centre)
    drawCircle(glassEdge(light, glassThumbRimAlpha(light)), r, centre, style = Stroke(GlassControlConstants.THUMB_RIM_PX * px))
}

/** The switch's alphas at position [t] (0 off, 1 on): the on-green, the track rim and the track fill. */
data class GlassSwitchAlphas(val on: Float, val edge: Float, val fill: Float)

fun glassSwitchAlphas(enabled: Boolean, t: Float): GlassSwitchAlphas = GlassSwitchAlphas(
    (if (enabled) GlassControlConstants.SWITCH_ON_ALPHA else GlassControlConstants.SWITCH_ON_ALPHA_DISABLED) * t,
    if (enabled) GlassControlConstants.SWITCH_EDGE_ALPHA else GlassControlConstants.SWITCH_EDGE_ALPHA_DISABLED,
    (if (enabled) GlassControlConstants.SWITCH_FILL_ALPHA else GlassControlConstants.SWITCH_FILL_ALPHA_DISABLED) *
        (1f - t * GlassControlConstants.SWITCH_FILL_ON_FACTOR),
)

/** Where the accent fill of a slider ends: the thumb centre, at [fraction] of the track [width] (M3 measures the track without the thumb). */
fun glassSliderFillEnd(fraction: Float, width: Float): Float = fraction.coerceIn(0f, 1f) * width

/** The slider's fill (accent) alpha. */
fun glassSliderFillAlpha(enabled: Boolean): Float =
    if (enabled) GlassControlConstants.SLIDER_FILL_ALPHA else GlassControlConstants.SLIDER_FILL_ALPHA_DISABLED

// ---- balls and badges

/** The ball's fill alpha: fill_alpha when on, disabled_fill_alpha when the band is bypassed. */
fun glassBallFillAlpha(enabled: Boolean, v: BallValues): Float = (if (enabled) v.fillAlpha else v.disabledFillAlpha).toFloat()

fun glassBallRimAlpha(light: Boolean, v: BallValues): Float = (if (light) v.rimAlphaLight else v.rimAlphaDark).toFloat()

/** The rim width of a ball (a selected one is 1.5 times as wide). */
fun glassBallRimWidth(selected: Boolean, v: BallValues, px: Float = 1f): Float =
    v.rimPx.toFloat() * (if (selected) GlassControlConstants.BALL_SELECTED_RIM_FACTOR else 1f) * px

/** The rim colour of a ball: the glass edge, or for a bypassed band the band colour (_glass_ball_pen's disabled_band_colour). */
fun glassBallRimColour(light: Boolean, enabled: Boolean, band: Color, v: BallValues): Color =
    if (enabled) glassEdge(light, glassBallRimAlpha(light, v)) else band.copy(alpha = glassBallRimAlpha(light, v))

/** The number on a ball: the band colour when bypassed, white on dark and the theme text on light otherwise. */
fun glassBallTextColour(light: Boolean, enabled: Boolean, band: Color, text: Color): Color =
    if (!enabled) band else if (light) text else Color.White

/** Draws a band ball of radius [r] at [centre]: tinted fill, rim, and the small shine at the upper left (only on a live band). */
fun DrawScope.drawGlassBall(
    centre: Offset, r: Float, band: Color, enabled: Boolean, selected: Boolean, light: Boolean, v: BallValues,
) {
    drawCircle(band.copy(alpha = glassBallFillAlpha(enabled, v)), r, centre)
    drawCircle(glassBallRimColour(light, enabled, band, v), r, centre, style = Stroke(glassBallRimWidth(selected, v, density)))
    if (enabled) {
        val d = 2f * r
        drawCircle(
            Color.White.copy(alpha = v.highlightAlpha.toFloat()), GlassControlConstants.BALL_SHINE_RADIUS * d,
            Offset(centre.x + GlassControlConstants.BALL_SHINE_X * d, centre.y + GlassControlConstants.BALL_SHINE_Y * d),
        )
    }
}

/** The small highlight of a badge bead: its centre as a fraction of the badge and its radius as a fraction of the width. */
fun glassBadgeHighlight(size: Float, inset: Float, v: BallValues): Triple<Float, Float, Float> {
    val w = size - 2 * inset
    return Triple(inset + w * v.highlightX.toFloat(), inset + w * v.highlightY.toFloat(), w * v.highlightRadius.toFloat())
}

/** What the EQ graph needs to draw its balls in Glass: the ball values, the family, and the theme's text colour (the number on a light ball). */
class GlassBallStyle(val values: BallValues, val light: Boolean, val text: Color)
