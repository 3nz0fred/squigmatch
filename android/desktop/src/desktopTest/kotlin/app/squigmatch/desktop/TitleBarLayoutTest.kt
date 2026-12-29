package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.desktop.chrome.ChromeRegions
import app.squigmatch.desktop.chrome.ChromeTabs
import app.squigmatch.desktop.chrome.Hit
import app.squigmatch.desktop.chrome.MIN_WINDOW_WIDTH_DP
import app.squigmatch.desktop.chrome.PxRect
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.desktop.chrome.chromeHit
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The title bar at every width: the window buttons keep their full size inside the window, and the rest gives way. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class TitleBarLayoutTest {
    private val longName = "FiiO Q15 Portable Desktop-class DAC Amp!"   // 40 characters
    private val devices = listOf(null, "FiiO KA15", longName)
    private val status = "Ready: 12,480 IEM measurements from 40 reviewers"

    private class Bar(val widthDp: Int, val density: Float, device: String?, status: String, selected: Int, ok: Boolean = true) {
        val regions = ChromeRegions()
        val width = (widthDp * density).toInt()
        val scene = ImageComposeScene(width, (60 * density).toInt(), Density(density)) {
            SmTheme(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat, SmDensity.Desktop, DesktopFonts) {
                TitleBar(status, ok, null, selected = selected, deviceName = device, onDevice = {}, onSearch = {}, onSettings = {}, regions = regions)
            }
        }
        init { repeat(6) { scene.render(it * 50_000_000L) } }
        private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
        val nodes = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }
        fun described(label: String) = nodes.filter { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
        fun texts(text: String) = nodes.filter { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }
        /** Where the node was laid out, not clipped to the window: a button pushed outside shows as such. */
        fun laidOut(label: String): Rect = described(label).single().let { n ->
            Rect(n.positionInRoot.x, n.positionInRoot.y, n.positionInRoot.x + n.size.width, n.positionInRoot.y + n.size.height)
        }
    }

    private fun bar(width: Int, device: String?, density: Float = 1f, selected: Int = 1, ok: Boolean = true, check: Bar.() -> Unit) {
        val b = Bar(width, density, device, status, selected, ok)
        try { b.check() } finally { b.scene.close() }
    }

    @Test fun theLongNameIsFortyCharacters() = assertEquals(40, longName.length)

    @Test fun theWindowButtonsKeepTheirFullWidthInsideTheWindow() {
        for (density in listOf(1f, 1.5f)) for (width in listOf(1440, 1280, MIN_WINDOW_WIDTH_DP)) for (device in devices) for (selected in ChromeTabs.indices) {
            bar(width, device, density, selected) {
                val at = "width=$width density=$density device=$device tab=$selected"
                val button = 46 * density
                listOf("Close" to 0, "Maximize" to 1, "Minimize" to 2).forEach { (label, fromRight) ->
                    val r = laidOut(label)
                    assertEquals(button, r.width, 1f, "$label width, $at")
                    assertEquals(this.width - fromRight * button, r.right, 1f, "$label right edge, $at")
                }
                // nothing else reaches under the buttons, and each part the native window is told about is whole
                val minimiseLeft = laidOut("Minimize").left
                val max = regions.maxButton!!
                val maxSeen = laidOut("Maximize")
                assertEquals(PxRect(maxSeen.left.toInt(), maxSeen.top.toInt(), maxSeen.right.toInt(), maxSeen.bottom.toInt()), max, "maximise region, $at")
                val parts = regions.clients()
                // an all-is-well status too wide to show is left out: no lone dot
                val anchor = 0
                assertEquals(ChromeTabs.size + 5 + anchor, parts.size, "tabs, search, device, settings, minimise, close, $at: $parts")
                val left = parts.filter { it.left < minimiseLeft.toInt() }
                left.forEach { assertTrue(it.right <= minimiseLeft && it.right - it.left >= 16 * density, "region $it reaches the buttons or is cut off, $at") }
                assertEquals(anchor, left.count { it.right - it.left < 30 * density }, "only the status anchor is small, $at")
                // somewhere left of the buttons still drags the window
                val gap = (0 until minimiseLeft.toInt()).count { x ->
                    chromeHit(x, (23 * density).toInt(), this.width, 640, 8, (46 * density).toInt(), false, max, parts, topBand = 1) == Hit.CAPTION &&
                        parts.none { p -> x >= p.left - 10 * density && x < p.right + 10 * density }
                }
                assertTrue(gap >= 16 * density, "a draggable gap of at least 16 dp, got $gap px, $at")
            }
        }
    }

    @Test fun theTabsKeepTheirLabelsAt1440WithADevice() = bar(1440, "FiiO KA15", selected = 0) {
        ChromeTabs.forEach { assertEquals(1, texts(it.title).size, "\"${it.title}\" is labelled") }
    }

    @Test fun theTabsBecomeIconsOnlyWhenThereIsNoRoom() {
        bar(MIN_WINDOW_WIDTH_DP, longName, selected = 0) {
            assertEquals(1, texts("IEMs").size, "the selected tab keeps its label")
            ChromeTabs.drop(1).forEach {
                assertTrue(texts(it.title).isEmpty(), "\"${it.title}\" is an icon")
                assertEquals(1, described(it.title).size, "and still has its name")
            }
        }
        bar(1920, longName, selected = 0) { ChromeTabs.forEach { assertEquals(1, texts(it.title).size) } }
    }

    @Test fun aLongDeviceNameIsKeptInTheAccessibleName() {
        for (width in listOf(1440, MIN_WINDOW_WIDTH_DP)) bar(width, longName) {
            assertEquals(1, described("$longName connected").size, "width=$width")
        }
    }

    @Test fun aProblemWithNoRoomIsADotThatIsStillNamed() = bar(1440, "FiiO KA15", selected = 0, ok = false) {
        assertTrue(texts(status).isEmpty(), "no cut-off status text")
        assertEquals(1, described(status).size, "the full text is on the dot")
        assertTrue(regions.clients().any { it.right - it.left < 30 }, "and the dot takes the pointer for its tooltip")
    }

    @Test fun anAllIsWellStatusWithNoRoomLeavesNoDot() = bar(1440, "FiiO KA15", selected = 0) {
        assertTrue(texts(status).isEmpty())
        assertTrue(described(status).isEmpty(), "no unlabelled dot")
    }

    @Test fun theSearchPlaceholderIsWholeOrOneWord() {
        for (width in listOf(1920, 1440, 1280, 1100, MIN_WINDOW_WIDTH_DP)) for (device in devices) bar(width, device, selected = 0) {
            assertEquals(1, texts("Search IEMs, presets, actions").size + texts("Search").size, "width=$width device=$device")
        }
        bar(1920, null, selected = 0) { assertEquals(1, texts("Search IEMs, presets, actions").size) }
        bar(1440, "FiiO KA15", selected = 0) {
            assertEquals(1, texts("Search IEMs, presets, actions").size, "the reference's case")
            assertEquals(1, texts("Ctrl K").size, "with its shortcut")
        }
    }

    /** The bar as pictures, to look at: .design/overhaul/look/titlebar-*.png. */
    @Test fun pictures() {
        val out = java.io.File("../../.design/overhaul/look").apply { mkdirs() }
        for (width in listOf(1920, 1440, 1100)) for ((name, ok) in listOf("ok" to true, "problem" to false)) for (device in listOf(null, "FiiO KA15")) {
            val png = renderPng(width, 46) {
                SmTheme(Appearance.spec("ocean"), SmMode.Light, SmMaterial.Flat, SmDensity.Desktop, DesktopFonts) {
                    TitleBar(status, ok, null, deviceName = device, onDevice = {}, onSearch = {}, onSettings = {}, windowBacked = true)
                }
            }
            java.io.File(out, "titlebar-$width-$name-${if (device == null) "nodevice" else "ka15"}.png").writeBytes(png)
        }
    }

    @Test fun aStatusWithRoomIsShown() = bar(1920, null, selected = 0) { assertEquals(1, texts(status).size) }
}
