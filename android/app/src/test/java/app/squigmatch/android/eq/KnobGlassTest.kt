package app.squigmatch.android.eq

import androidx.compose.ui.graphics.Color
import app.squigmatch.android.ui.theme.GlassKnobGeometry
import app.squigmatch.android.ui.theme.KnobValues
import app.squigmatch.android.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.glassEdge
import app.squigmatch.android.ui.theme.glassKnobTrackAlpha
import app.squigmatch.android.ui.theme.knobArcSweep
import app.squigmatch.android.ui.theme.knobPointerAngle
import app.squigmatch.android.ui.theme.knobStartAngle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class KnobGlassTest {
    private val v: KnobValues = StyleSpecs.parse(File("../../squigmatch/data/styles.json").readText())!!.knob

    @Test fun arcSweepMatchesCurrentScale() {
        // Compose angles: clockwise from east, so the bottom-left stop (225 counter-clockwise) is 135 and the top is 270
        assertEquals(135f, knobStartAngle(v))
        assertEquals(Pair(270f, 0f), knobArcSweep(0.5f, true, v))
        assertEquals(Pair(270f, 135f), knobArcSweep(1f, true, v))
        assertEquals(Pair(135f, 135f), knobArcSweep(0f, true, v))
        assertEquals(Pair(135f, 0f), knobArcSweep(0f, false, v))
        assertEquals(Pair(135f, 270f), knobArcSweep(1f, false, v))
        assertEquals(Pair(135f, 270f), knobArcSweep(2f, false, v))      // clamped
        assertEquals(405f, knobPointerAngle(1f, v))
        assertEquals(135f, knobPointerAngle(0f, v))
    }

    @Test fun geometryScalesFromTheDesignSquare() {
        val g = GlassKnobGeometry(120f, 1f, v)
        assertEquals(1f, g.k)
        assertEquals(60f, g.c)
        assertEquals(v.arcRadius.toFloat(), g.rArc)
        assertEquals(v.capRadius.toFloat(), g.rCap)
        assertEquals(v.arcWidthPx.toFloat(), g.w)
        assertEquals(v.capRimPx.toFloat(), g.capRim)
        assertEquals(60f + v.highlightDy.toFloat(), g.highlightCentre.y)
        val half = GlassKnobGeometry(60f, 1f, v)
        assertEquals(0.5f, half.k)
        assertEquals(v.arcRadius.toFloat() / 2, half.rArc)
        assertEquals(v.pointerRadius.toFloat() / 2, half.pointerRadius)
    }

    @Test fun floorsApplyAtSmallSizes() {
        // 48 px at 1 px per dp: k = 0.4
        val small = GlassKnobGeometry(48f, 1f, v)
        assertEquals(v.arcMinPx.toFloat(), small.w)                       // 7 * 0.4 = 2.8 < 3
        assertEquals(1f, small.capRim)                                    // 1.2 * 0.4 = 0.48 < 1
        assertEquals(v.pointerDotMinPx.toFloat(), small.pointerDot)       // 4 * 0.4 = 1.6 < 2
        val dense = GlassKnobGeometry(360f, 3f, v)                        // k = 3: past every floor
        assertEquals(v.arcWidthPx.toFloat() * 3f, dense.w, 1e-4f)
        assertEquals(v.capRimPx.toFloat() * 3f, dense.capRim, 1e-4f)
        assertEquals(v.pointerDotPx.toFloat() * 3f, dense.pointerDot, 1e-4f)
        val floored = GlassKnobGeometry(144f, 3f, v)                      // k = 1.2: the floors are 3 dp = 9 px and so on
        assertEquals(v.arcMinPx.toFloat() * 3f, floored.w, 1e-4f)
    }

    @Test fun trackAndEdgeColours() {
        assertEquals(v.trackAlpha.toFloat(), glassKnobTrackAlpha(false, v), 1e-6f)
        assertEquals((v.trackAlpha * v.trackLightFactor).toFloat(), glassKnobTrackAlpha(true, v), 1e-6f)
        assertEquals(Color.White.copy(alpha = 0.25f), glassEdge(false, 0.25f))
        assertEquals(Color.Black.copy(alpha = 0.25f), glassEdge(true, 0.25f))
        assertEquals(Color.White.copy(alpha = 1f), glassEdge(false, 3f))
    }
}
