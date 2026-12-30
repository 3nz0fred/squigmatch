package app.squigmatch.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.chart.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChartMouseTest {
    @Test fun inlineMatch() = exercise(false)
    @Test fun compare() = exercise(true)

    private fun exercise(compare: Boolean) {
        val data = sampleChartData()
        val curves = CompareChartData(data.freqs, listOf(
            CompareSeries("one", "One", data.src!!, 0xff00ffff.toInt()),
        ), DbRange(50f, 90f), 70f, null)
        val view = mutableStateOf(FreqWindow.FULL)
        val db = mutableStateOf(1f)
        val page = ScrollState(0)
        val scene = ImageComposeScene(600, 360, Density(1f)) {
            Column(Modifier.verticalScroll(page)) {
                val size = Modifier.fillMaxWidth().height(300.dp)
                if (compare) SharedCompareChart(
                    curves, size, freqWindow = view.value.toPair(), dbZoom = db.value,
                    onZoomGesture = { anchor, pan, factor -> view.value = view.value.transformed(factor, anchor, pan) },
                    onDbScale = { db.value *= it },
                    onDoubleTap = { view.value = FreqWindow.FULL; db.value = 1f },
                )
                else ResponseChart(data, size, animate = false)
                Spacer(Modifier.height(800.dp))
            }
        }
        var time = 1000L
        fun frame(): ByteArray {
            repeat(2) { scene.render(time * 1_000_000).close(); time += 16 }
            return scene.render(time * 1_000_000).use { it.encodeToData()!!.use { bytes -> bytes.bytes } }
        }
        val at = Offset(250f, 150f)
        fun send(type: PointerEventType, pos: Offset = at, wheel: Float = 0f, ctrl: Boolean = false, down: Boolean = false) {
            time += 32
            scene.sendPointerEvent(type, pos, scrollDelta = Offset(0f, wheel), timeMillis = time,
                type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = down),
                keyboardModifiers = PointerKeyboardModifiers(isCtrlPressed = ctrl))
        }
        try {
            frame()
            val plain = frame()
            send(PointerEventType.Move)
            val hover = frame()
            assertFalse(plain.contentEquals(hover), "hover")
            send(PointerEventType.Scroll, wheel = 1f)
            assertArrayEquals(hover, frame(), "wheel at minimum")
            send(PointerEventType.Scroll, wheel = -3f)
            val zoom = frame()
            assertFalse(hover.contentEquals(zoom), "frequency zoom")
            send(PointerEventType.Scroll, wheel = -2f, ctrl = true)
            val level = frame()
            assertFalse(zoom.contentEquals(level), "dB zoom")
            send(PointerEventType.Press, down = true)
            val end = Offset(340f, at.y)
            send(PointerEventType.Move, end, down = true)
            send(PointerEventType.Release, end)
            send(PointerEventType.Move)
            assertFalse(level.contentEquals(frame()), "pan")
            time += 600
            repeat(2) {
                send(PointerEventType.Press, down = true)
                send(PointerEventType.Release)
                time += 70
            }
            assertArrayEquals(hover, frame(), "double click resets both axes")
            send(PointerEventType.Move, Offset(250f, 330f))
            assertArrayEquals(plain, frame(), "leave")
            assertEquals(0, page.value)
            assertEquals(FreqWindow.FULL, view.value)
            assertEquals(1f, db.value)
            scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch, timeMillis = time + 100)
            assertFalse(plain.contentEquals(frame()), "touch press still shows the cursor")
            scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch, timeMillis = time + 200)
            assertArrayEquals(plain, frame(), "touch release clears the cursor")
        } finally {
            scene.close()
        }
    }
}
