package app.squigmatch.desktop

import app.squigmatch.desktop.chrome.HandleWatcher
import app.squigmatch.desktop.chrome.handleChanged
import app.squigmatch.desktop.chrome.trackMouseEventSize
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When the window gets a new native handle (a peer made again, a display change), the chrome has to go onto it again. */
class ChromeHandleTest {
    @Test fun aHandleChangeIsOnlyANewNonZeroHandle() {
        assertFalse(handleChanged(100L, 100L))
        assertFalse(handleChanged(100L, null), "no peer right now is not a change")
        assertFalse(handleChanged(100L, 0L))
        assertTrue(handleChanged(100L, 200L))
        assertTrue(handleChanged(null, 200L), "the first handle is a change")
    }

    @Test fun theWatcherReinstallsOncePerNewHandle() {
        var handle: Long? = 100L
        val installs = mutableListOf<Long>()
        val w = HandleWatcher({ handle }, { installs += it })
        w.installedOn(100L)
        assertFalse(w.check()); assertEquals(emptyList<Long>(), installs)
        handle = null                                  // removeNotify: no peer
        assertFalse(w.check())
        handle = 300L                                  // addNotify: a new window handle
        assertTrue(w.check()); assertEquals(listOf(300L), installs)
        assertFalse(w.check(), "the same new handle does not install twice")
        handle = 400L                                  // and it can happen again (a second monitor change)
        assertTrue(w.check()); assertEquals(listOf(300L, 400L), installs)
    }

    @Test fun trackMouseEventIsTheRightSizeForThePointerSize() {
        assertEquals(24, trackMouseEventSize(8), "x64")
        assertEquals(16, trackMouseEventSize(4), "x86")
    }
}
