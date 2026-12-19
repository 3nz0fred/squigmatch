package app.squigmatch.desktop

import app.squigmatch.desktop.chrome.Hit
import app.squigmatch.desktop.chrome.PxRect
import app.squigmatch.desktop.chrome.chromeHit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChromeHitTest {
    private val max = PxRect(1300, 0, 1346, 46)
    private val clients = listOf(PxRect(100, 6, 400, 40), PxRect(1346, 0, 1392, 46))
    private fun hit(x: Int, y: Int, maximized: Boolean = false) = chromeHit(x, y, 1440, 900, 8, 46, maximized, max, clients)

    @Test fun edgesAndCornersResize() {
        assertEquals(Hit.TOPLEFT, hit(2, 2)); assertEquals(Hit.TOPRIGHT, hit(1438, 3)); assertEquals(Hit.TOP, hit(700, 3))
        assertEquals(Hit.LEFT, hit(3, 400)); assertEquals(Hit.RIGHT, hit(1436, 400)); assertEquals(Hit.BOTTOM, hit(700, 897))
        assertEquals(Hit.BOTTOMLEFT, hit(3, 890)); assertEquals(Hit.BOTTOMRIGHT, hit(1437, 897))
        assertEquals(Hit.TOPLEFT, hit(3, 12)); assertEquals(Hit.BOTTOMRIGHT, hit(1437, 886))
    }

    @Test fun theTopEdgeIsThinnerThanTheSides() {
        assertEquals(Hit.CAPTION, hit(700, 5)); assertEquals(Hit.TOP, hit(700, 3)); assertEquals(Hit.LEFT, hit(3, 400))
        assertEquals(Hit.CLIENT, hit(1360, 5), "the top of Close stays a button")
    }

    @Test fun titleBarDragsExceptOverControls() {
        assertEquals(Hit.CAPTION, hit(700, 20))
        assertEquals(Hit.CLIENT, hit(200, 20))
        assertEquals(Hit.CLIENT, hit(1360, 20))
        assertEquals(Hit.MAXBUTTON, hit(1320, 20))
    }

    @Test fun contentBelowTheTitleBarIsClient() {
        assertEquals(Hit.CLIENT, hit(700, 46)); assertEquals(Hit.CLIENT, hit(700, 500)); assertEquals(Hit.CLIENT, hit(-5, 20))
    }

    @Test fun maximisedWindowHasNoResizeEdges() {
        assertEquals(Hit.CAPTION, hit(700, 2, maximized = true)); assertEquals(Hit.CLIENT, hit(2, 400, maximized = true))
        assertEquals(Hit.MAXBUTTON, hit(1320, 0, maximized = true))
    }

    @Test fun fixedSizeWindowHasNoResizeEdges() {
        assertEquals(Hit.CAPTION, chromeHit(700, 2, 1440, 900, 8, 46, false, max, clients, resizable = false))
    }
}
