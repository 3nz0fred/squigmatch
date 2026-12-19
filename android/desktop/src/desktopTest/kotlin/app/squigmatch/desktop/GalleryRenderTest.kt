package app.squigmatch.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.LocalSmForcedState
import app.squigmatch.shared.ui.tokens.SmForcedState
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GalleryRenderTest {
    private val ocean = galleryThemes().first { it.id == "ocean" }
    private val amber = ThemeSpec(name = "Amber", seed = "#E8A317", id = "amber", level = 1)

    private fun pixels(png: ByteArray): Bitmap = Bitmap.makeFromImage(Image.makeFromEncoded(png))

    @Test fun theGalleryRendersInEveryModeAndMaterial() {
        for ((mode, material) in listOf(SmMode.Dark to SmMaterial.Flat, SmMode.Light to SmMaterial.Flat, SmMode.Dark to SmMaterial.Glass, SmMode.Black to SmMaterial.Flat)) {
            val bmp = pixels(renderGalleryPng(amber, mode, material, 900, 700))
            assertEquals(900, bmp.width)
            val colours = HashSet<Int>()
            for (x in 0 until 900 step 7) for (y in 0 until 700 step 7) colours += bmp.getColor(x, y)
            assertTrue(colours.size > 20, "$mode $material drew something: ${colours.size} colours")
        }
    }

    @Test fun aButtonLooksDifferentWhenHoveredPressedAndDisabled() {
        fun fill(kind: SmButtonKind, forced: SmForcedState?, enabled: Boolean): Int {
            val png = renderPng(160, 70) {
                SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, fonts = DesktopFonts) {
                    SmBackdrop {
                        Box(Modifier.padding(16.dp)) {
                            CompositionLocalProvider(LocalSmForcedState provides forced) { SmButton("Go", {}, Modifier.size(100.dp, 32.dp), kind = kind, enabled = enabled) }
                        }
                    }
                }
            }
            return pixels(png).getColor(24, 32)   // inside the button, clear of its text
        }
        for (kind in SmButtonKind.entries) {
            val base = fill(kind, null, true)
            assertNotEquals(base, fill(kind, SmForcedState(hover = true), true), "$kind hover")
            assertNotEquals(fill(kind, SmForcedState(hover = true), true), fill(kind, SmForcedState(pressed = true), true), "$kind pressed")
            assertNotEquals(base, fill(kind, null, false), "$kind disabled")
        }
    }

    @Test fun aNumberFieldDoesNotCallBackWithoutUserInput() {
        var calls = 0
        renderPng(300, 100) {
            SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, fonts = DesktopFonts) {
                androidx.compose.foundation.layout.Column {
                    app.squigmatch.shared.ui.components.SmNumberField(0.707, { calls++ }, Modifier.size(120.dp, 32.dp), decimals = 1)
                    app.squigmatch.shared.ui.components.SmNumberField(0.707, { calls++ }, Modifier.size(120.dp, 32.dp), decimals = 1, locked = true, lockedBy = "KA15")
                }
            }
        }
        assertEquals(0, calls)
    }
}
