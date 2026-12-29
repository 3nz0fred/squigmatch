package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import app.squigmatch.desktop.chrome.ChromeRegions
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import java.io.File
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The title bar shows the app's icon in every mode and material. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class TitleBarBrandRenderTest {
    @Test fun theIconIsDrawnBesideTheName() {
        val out = File("build/brand-renders").apply { mkdirs() }
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) for (material in SmMaterial.entries) for (density in listOf(1f, 1.5f)) {
            val scene = ImageComposeScene((900 * density).toInt(), (48 * density).toInt(), Density(density)) {
                SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                    Box(Modifier.background(LocalSmTokens.current.bg)) {
                        TitleBar("Ready", true, null, selected = 0, deviceName = null, onDevice = {}, onSearch = {}, onSettings = {}, regions = ChromeRegions())
                    }
                }
            }
            try {
                repeat(5) { scene.render(it * 50_000_000L) }
                val image = scene.render(400_000_000L)
                File(out, "${mode.name}-${material.name}-$density.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                // the icon's green dot: the source and target curves meeting
                val bitmap = org.jetbrains.skia.Bitmap().apply { allocPixels(image.imageInfo) }
                image.readPixels(bitmap)
                val green = (0 until (40 * density).toInt()).sumOf { x ->
                    (0 until bitmap.height).count { y -> bitmap.getColor(x, y).let { c -> c shr 8 and 0xff > 150 && c shr 16 and 0xff < 90 && c and 0xff in 90..170 } }
                }
                assertTrue(green > 0, "no icon in $mode $material $density")
            } finally {
                scene.close()
            }
        }
    }
}
