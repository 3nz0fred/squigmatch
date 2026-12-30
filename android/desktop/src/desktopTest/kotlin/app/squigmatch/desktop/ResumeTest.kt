package app.squigmatch.desktop

import app.squigmatch.desktop.chrome.isResumeMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

class ResumeTest {
    @Test fun coalescePowerAndDisplayNotifications() {
        val fired = CountDownLatch(1)
        var count = 0
        val timer = resumeTimer(20) { count++; fired.countDown() }
        SwingUtilities.invokeAndWait {
            for ((msg, param) in listOf(0x218 to 18L, 0x218 to 7L, 0x7e to 0L)) {
                assertTrue(isResumeMessage(msg, param))
                timer.restart()
            }
        }
        assertTrue(fired.await(3, TimeUnit.SECONDS))
        SwingUtilities.invokeAndWait { assertEquals(1, count); assertTrue(!timer.isRunning) }
    }
}
