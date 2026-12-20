package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.chart.sampleChartData
import app.squigmatch.shared.match.ui.FullscreenChart
import app.squigmatch.shared.match.ui.matchChartColors
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** The full-screen chart must not ease its curves while a fit streams its live EQ (the card's chart already does not). */
class FullscreenChartAnimateTest {
    private val ocean = galleryThemes().first { it.id == "ocean" }

    /** Renders the dialog, changes the data, and returns the frame right after the change and the frame 500 ms later. */
    private fun frames(animate: Boolean): Pair<ByteArray, ByteArray> {
        var data by mutableStateOf(sampleChartData(points = 60))
        val scene = ImageComposeScene(900, 600, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides inMemoryPlatformServices()) {
                SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, density = SmDensity.Phone, fonts = DesktopFonts) {
                    val colors = matchChartColors()
                    FullscreenChart(data, colors, emptySet(), {}, {}, animate = animate)
                }
            }
        }
        try {
            var t = 0L
            repeat(30) { scene.render(t); t += 50_000_000L }
            val base = sampleChartData(points = 60)
            data = base.copy(src = base.src?.map { it + 6f }?.toFloatArray())
            scene.render(t); t += 16_000_000L
            val first = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            repeat(10) { t += 50_000_000L; scene.render(t) }
            val later = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            return first to later
        } finally { scene.close() }
    }

    @Test fun withAnimationOffAChangeIsShownAtOnce() {
        val (first, later) = frames(animate = false)
        assertArrayEquals(first, later, "no easing: the first frame after the change is already the final one")
    }

    @Test fun withAnimationOnTheChangeEasesIn() {
        val (first, later) = frames(animate = true)
        assertFalse(first.contentEquals(later), "control: with animation the first frame is mid-transition")
    }
}
