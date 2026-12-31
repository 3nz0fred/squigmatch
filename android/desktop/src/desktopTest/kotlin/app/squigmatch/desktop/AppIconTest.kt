package app.squigmatch.desktop

import java.awt.GraphicsEnvironment
import javax.swing.JFrame
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test

/** One icon file serves the launcher, the window and the title bar. */
class AppIconTest {
    private val sizes = listOf(16, 24, 32, 48, 64, 128, 256)

    @Test fun startupAndWindowShareTheSameResources() {
        val preparing = CompletableFuture.supplyAsync { Triple(appIconImages(), Fonts.text, Fonts.mono) }
        val icon = appIconImage(20)
        val text = Fonts.text
        val mono = Fonts.mono
        val prepared = preparing.get(10, TimeUnit.SECONDS)
        assertSame(prepared.first.first { it.width == 24 }, icon)
        assertSame(prepared.second, text)
        assertSame(prepared.third, mono)
    }

    @Test fun everySizeIsRead() {
        val images = appIconImages()
        assertEquals(sizes, images.map { it.width })
        assertEquals(sizes, images.map { it.height })
    }

    @Test fun theWindowGetsEverySize() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame()   // never shown
        try {
            frame.setAppIcon()
            assertEquals(sizes, frame.iconImages.map { it.getWidth(null) })
        } finally {
            frame.dispose()
        }
    }

    @Test fun theTitleBarPicksTheSmallestSizeThatIsBigEnough() {
        assertEquals(24, appIconImage(20).width)
        assertEquals(32, appIconImage(30).width)
        assertEquals(256, appIconImage(999).width)
    }
}
