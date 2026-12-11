package app.squigmatch.android.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private fun src(path: String) = File("../../squigmatch/ui/$path").readText()

class GlassControlsTest {
    private val v = StyleSpecs.parse(File("../../squigmatch/data/styles.json").readText())!!

    @Test fun ballAlphasAndRimComeFromTheValues() {
        assertEquals(v.ball.fillAlpha.toFloat(), glassBallFillAlpha(true, v.ball))
        assertEquals(v.ball.disabledFillAlpha.toFloat(), glassBallFillAlpha(false, v.ball))
        assertEquals(v.ball.rimAlphaDark.toFloat(), glassBallRimAlpha(false, v.ball))
        assertEquals(v.ball.rimAlphaLight.toFloat(), glassBallRimAlpha(true, v.ball))
        assertEquals(v.ball.rimPx.toFloat(), glassBallRimWidth(false, v.ball))
        assertEquals(v.ball.rimPx.toFloat() * 1.5f, glassBallRimWidth(true, v.ball))
    }

    @Test fun disabledBallRimIsTheBandColour() {
        val band = Color(0xFFFF9F0A)
        assertEquals(glassEdge(false, v.ball.rimAlphaDark.toFloat()), glassBallRimColour(false, true, band, v.ball))
        assertEquals(glassEdge(true, v.ball.rimAlphaLight.toFloat()), glassBallRimColour(true, true, band, v.ball))
        assertEquals(band.copy(alpha = v.ball.rimAlphaDark.toFloat()), glassBallRimColour(false, false, band, v.ball))
    }

    @Test fun ballNumberColour() {
        val band = Color(0xFF30D158)
        val text = Color(0xFF1C1C1E)
        assertEquals(Color.White, glassBallTextColour(false, true, band, text))
        assertEquals(text, glassBallTextColour(true, true, band, text))
        assertEquals(band, glassBallTextColour(false, false, band, text))
        assertEquals(band, glassBallTextColour(true, false, band, text))
    }

    @Test fun capGradientAlphasFromTheValues() {
        // the cap brush is built from cap_top_alpha / cap_bottom_alpha: check them through the colours' source values
        assertEquals(0.55, v.knob.capTopAlpha)
        assertEquals(0.12, v.knob.capBottomAlpha)
        val g = GlassKnobGeometry(120f, 1f, v.knob)
        assertTrue(g.rCap < g.rArc)
    }

    @Test fun switchAlphas() {
        val off = glassSwitchAlphas(true, 0f)
        assertEquals(0f, off.on)
        assertEquals(0.35f, off.edge)
        assertEquals(0.22f, off.fill)
        val on = glassSwitchAlphas(true, 1f)
        assertEquals(0.9f, on.on)
        assertEquals(0.11f, on.fill, 1e-6f)
        val dis = glassSwitchAlphas(false, 1f)
        assertEquals(0.4f, dis.on)
        assertEquals(0.18f, dis.edge)
        assertEquals(0.05f, dis.fill, 1e-6f)
    }

    @Test fun sliderFillEndIsTheThumbCentre() {
        assertEquals(0f, glassSliderFillEnd(0f, 300f))
        assertEquals(150f, glassSliderFillEnd(0.5f, 300f))
        assertEquals(300f, glassSliderFillEnd(1f, 300f))
        assertEquals(300f, glassSliderFillEnd(2f, 300f))
    }

    @Test fun ballRimScalesWithDensity() {
        assertEquals(v.ball.rimPx.toFloat() * 3f, glassBallRimWidth(false, v.ball, 3f), 1e-5f)
        assertEquals(v.ball.rimPx.toFloat() * 1.5f * 3f, glassBallRimWidth(true, v.ball, 3f), 1e-5f)
    }

    @Test fun otherLiteralConstants() {
        assertEquals(1.5f, GlassControlConstants.THUMB_SHADOW_MIN_OFFSET)
        assertEquals(0.3f, GlassControlConstants.THUMB_SHADOW_OFFSET_FACTOR)
        assertEquals(2f, GlassControlConstants.SWITCH_INSET)
        assertEquals(0.35f, GlassControlConstants.SLIDER_TRACK_EDGE_ALPHA)
        assertEquals(0.22f, GlassControlConstants.SLIDER_TRACK_FILL_ALPHA)
        assertEquals(1f, GlassControlConstants.THUMB_RIM_PX)
        assertEquals(1f, GlassControlConstants.SWITCH_EDGE_PX)
        assertEquals(1f, GlassControlConstants.SLIDER_TRACK_EDGE_PX)
        assertEquals(1f, GlassControlConstants.BADGE_INSET_PX)
        assertTrue("adjusted(1, 1, -1, -1)" in src("eq_editor.py"))
    }

    @Test fun sliderFillAlpha() {
        assertEquals(0.9f, glassSliderFillAlpha(true))
        assertEquals(0.35f, glassSliderFillAlpha(false))
    }

    @Test fun greenIsTheFamilys() {
        assertEquals(Color(0xFF30D158), glassGreen(false))
        assertEquals(Color(0xFF34C759), glassGreen(true))
    }

    // ---- the mirrored literals still match the Python source

    @Test fun thumbConstantsMatchWidgetsPy() {
        val w = src("widgets.py")
        assertTrue("QColor(0, 0, 0, 55)" in w)
        assertEquals(55f / 255f, GlassControlConstants.THUMB_SHADOW_ALPHA)
        assertTrue("max(1.5, r * 0.3)" in w)
        assertTrue("QColor(255, 255, 255, 217 if enabled else 120)" in w)
        assertTrue("QColor(255, 255, 255, 89 if enabled else 50)" in w)
        assertTrue("glass_edge(0.9 if style.THEME != \"light\" else 0.45), 1.0)" in w)
        assertEquals(217f / 255f, GlassControlConstants.THUMB_TOP_ALPHA)
        assertEquals(120f / 255f, GlassControlConstants.THUMB_TOP_ALPHA_DISABLED)
        assertEquals(89f / 255f, GlassControlConstants.THUMB_BOTTOM_ALPHA)
        assertEquals(50f / 255f, GlassControlConstants.THUMB_BOTTOM_ALPHA_DISABLED)
        assertEquals(0.9f, GlassControlConstants.THUMB_RIM_ALPHA_DARK)
        assertEquals(0.45f, GlassControlConstants.THUMB_RIM_ALPHA_LIGHT)
    }

    @Test fun switchConstantsMatchWidgetsPy() {
        val w = src("widgets.py")
        assertTrue("TRACK_W, TRACK_H = 38, 22" in w)
        assertEquals(22f, GlassControlConstants.SWITCH_TRACK_H)
        assertTrue("on.setAlphaF((0.9 if self.isEnabled() else 0.4) * t)" in w)
        assertTrue("glass_edge(0.35 if self.isEnabled() else 0.18)" in w)
        assertTrue("glass_edge((0.22 if self.isEnabled() else 0.1) * (1 - t * 0.5))" in w)
        assertTrue("x = track.left() + 2 + t * (self.TRACK_W - d - 4)" in w)
        assertTrue("d = self.TRACK_H - 4" in w)
        assertTrue("setDuration(160)" in w)
        assertEquals(160, GlassControlConstants.SWITCH_DURATION_MS)
    }

    @Test fun sliderConstantsMatchWidgetsPy() {
        val w = src("widgets.py")
        assertTrue("THUMB = 10" in w)
        assertTrue("TRACK = 6" in w)
        assertTrue("colour.setAlphaF(0.9 if self.isEnabled() else 0.35)" in w)
        assertTrue("p.setPen(QPen(glass_edge(0.35), 1.0))\n        p.setBrush(glass_edge(0.22))" in w.replace("\r\n", "\n"))
        assertTrue("self.THUMB + (2 if self.isSliderDown() else 0)" in w)
        assertEquals(10f, GlassControlConstants.SLIDER_THUMB_RADIUS)
        assertEquals(6f, GlassControlConstants.SLIDER_TRACK)
        assertEquals(2f, GlassControlConstants.SLIDER_PRESSED_GROW)
    }

    @Test fun greenAndBallLiteralsMatchPython() {
        val st = src("style.py")
        assertTrue("\"GREEN\": \"#30D158\"" in st)
        assertTrue("\"GREEN\": \"#34C759\"" in st)
        val eq = src("eq_editor.py")
        assertTrue("path.addEllipse(QPointF(-0.17, -0.2), 0.12, 0.12)" in eq)
        assertEquals(-0.17f, GlassControlConstants.BALL_SHINE_X)
        assertEquals(-0.2f, GlassControlConstants.BALL_SHINE_Y)
        assertEquals(0.12f, GlassControlConstants.BALL_SHINE_RADIUS)
        assertTrue("rim * (1.5 if i == self._selected else 1.0)" in eq)
        assertTrue("sizes.append(22)" in eq)
        assertTrue("max(1.0, float(v[\"cap_rim_px\"]) * k)" in eq)
        assertEquals(1f, GlassControlConstants.KNOB_CAP_RIM_MIN_PX)
    }
}
