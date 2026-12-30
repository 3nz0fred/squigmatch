package app.squigmatch.shared.listen

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Listen plays the EQ on screen: changes are sent after a short pause, and it stops when there is nothing to play. */
class ListenControllerTest {
    private fun eq(gain: Double) = EqDocument(-1.0, listOf(EqBandDto("PK", 1000.0, gain, 1.0, true)))

    private val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Any?>>())
    @Volatile private var failures = 0
    @Volatile private var held: java.util.concurrent.CountDownLatch? = null
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            // the engine takes the EQ, then is slow to answer
            if (fn == "ab_desk_set") held?.let { held = null; calls += fn to args.firstOrNull(); it.await(); return "{}" }
            if (fn == "ab_desk_set" && failures-- > 0) throw Engine.EngineError("The preview didn't answer.")
            calls += fn to args.firstOrNull(); return "{}"
        }
    })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val listen = ListenController(engine, scope, Dispatchers.IO, delayMs = 60) { said += it }

    @Test fun aCancelledPickerLeavesTheSignalAlone() = kotlinx.coroutines.runBlocking {
        assertEquals(null, listen.loadSignal { null })
        assertTrue(calls.isEmpty())
        val name = "long".repeat(40) + ".wav"
        assertEquals(name, listen.loadSignal { "folder/$name" })
        assertEquals("ab_desk_load_file", calls.single().first)
        listen.start("iem", eq(1.0), "eq", "custom_file", true)
        waitFor { listen.ui.value.playing }
        listen.set(sound = "pink_noise")
        listen.set(sound = "custom_file")
        waitFor { sent().size == 2 }
    }

    @AfterEach fun cleanUp() = scope.cancel()

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!what()) { assertTrue(System.currentTimeMillis() < end, "timed out: $calls"); Thread.sleep(5) }
    }

    private fun sent() = calls.filter { it.first == "ab_desk_set" }.map { it.second }
    private fun json(doc: EqDocument) = Engine.json.encodeToString(EqDocument.serializer(), doc)

    private fun play() {
        listen.start("iem", eq(1.0), "eq", "pink_noise", true)
        waitFor { listen.ui.value.playing }
    }

    @Test fun aChangedEqIsSentOnceItSettles() {
        play()
        listen.follow("iem", eq(2.0))
        listen.follow("iem", eq(3.0))
        waitFor { sent().isNotEmpty() }
        Thread.sleep(150)
        assertEquals(listOf<Any?>(json(eq(3.0))), sent())
    }

    @Test fun theSameEqIsNotSentAgain() {
        play()
        listen.follow("iem", eq(1.0))
        Thread.sleep(200)
        assertTrue(sent().isEmpty())
    }

    @Test fun switchingSourceSendsThatEq() {
        play()
        listen.follow("editor", eq(4.0))
        waitFor { sent().isNotEmpty() }
        assertEquals("editor", listen.ui.value.source)
        assertEquals(listOf<Any?>(json(eq(4.0))), sent())
    }

    @Test fun nothingToPlayStopsAndSaysSo() {
        play()
        listen.follow("headphone", null)
        waitFor { !listen.ui.value.playing && calls.any { it.first == "ab_desk_stop" } }
        assertTrue(calls.any { it.first == "ab_desk_stop" })
        assertTrue(said.single().contains("stopped"), said.toString())
    }

    @Test fun aFailedSendIsTriedAgain() {
        play()
        failures = 1
        listen.follow("iem", eq(7.0))
        waitFor { sent().isNotEmpty() }
        assertEquals(listOf<Any?>(json(eq(7.0))), sent())
        assertTrue(said.isEmpty(), said.toString())
    }

    @Test fun undoingAnEditWhileItIsBeingSentSendsTheEarlierEqAgain() {
        play()
        val answer = java.util.concurrent.CountDownLatch(1)
        held = answer
        listen.follow("iem", eq(2.0))
        waitFor { sent().size == 1 }
        listen.follow("iem", eq(1.0))   // Undo, before the engine has answered
        answer.countDown()
        waitFor { sent().size == 2 }
        assertEquals(listOf<Any?>(json(eq(2.0)), json(eq(1.0))), sent())
    }

    @Test fun anEngineRestartStopsThePreviewAndSaysSo() {
        play()
        listen.engineRestarted()
        assertFalse(listen.ui.value.playing)
        assertTrue(said.single().contains("restarted"))
    }

    @Test fun resumeAfterRestartNeverReplaysAudio() {
        play()
        listen.engineRestarted()
        kotlinx.coroutines.runBlocking { listen.afterResume() }
        assertFalse(listen.ui.value.playing)
        assertEquals("after_resume", calls.last().first)
        assertEquals(1, calls.count { it.first == "ab_desk_start" })
    }

    @Test fun nothingIsSentWhenNotPlaying() {
        listen.follow("iem", eq(2.0))
        Thread.sleep(150)
        assertTrue(calls.isEmpty())
        assertFalse(listen.ui.value.playing)
    }
}
