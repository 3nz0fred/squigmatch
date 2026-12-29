package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.CoroutineContext

/** An import the engine takes a while over (a Wavelet curve is fitted) never lands on something newer. */
class EqSlowImportTest {
    /** The engine calls wait here until a test lets them run, in the order it chooses. */
    private val waiting = mutableListOf<Runnable>()
    private val slow = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
    }
    private fun answer(i: Int = 0) = waiting.removeAt(i).run()
    private fun answerAll() { while (waiting.isNotEmpty()) answer() }
    private var stops = 0

    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            if (fn == "eq_fit_stop") stops++
            if (fn != "eq_from_text") return "{}"
            val text = args[0] as String
            val doc = if (text.startsWith("bad")) EqDocument(warnings = listOf("Wavelet curve not read: too short."))
            else EqDocument(-4.0, listOf(EqBandDto("PK", text.substringAfter(' ').toDouble(), 4.0, 1.0, true)),
                if (text.startsWith("fit")) listOf("Wavelet fit within 0.3 dB: 1 band (20 Hz to 16 kHz).") else emptyList())
            return Engine.json.encodeToString(EqDocument.serializer(), doc)
        }
    })
    private val vm = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), slow)
    private fun fcs() = vm.ui.value.eq.bands.map { it.fc }

    @Test fun theLaterImportWinsWhicheverAnswersFirst() {
        vm.paste("GraphicEQ: 100")
        vm.importFile("two", "GraphicEQ: 200")
        answer(1); answer(0)
        assertEquals(0, stops, "a newer curve ends the older fit by itself")
        assertEquals(listOf(200.0), fcs())
        vm.paste("GraphicEQ: 300")
        vm.paste("GraphicEQ: 400")
        answer(); answer()
        assertEquals(listOf(400.0), fcs())
        vm.undo()
        assertEquals(listOf(200.0), fcs(), "one step: the dropped import left none")
    }

    @Test fun itSaysItIsFittingUntilTheAnswerComes() {
        assertFalse(vm.ui.value.fitting)
        vm.paste("GraphicEQ: 100")
        assertTrue(vm.ui.value.fitting)
        vm.consumeMessage()
        vm.edit(0) { it.copy(gain = 1.0) }
        assertTrue(vm.ui.value.fitting, "neither a message going nor an edit ends it")
        answer()
        assertFalse(vm.ui.value.fitting)
    }

    @Test fun cancelStopsTheFitAndLoadsNothing() {
        val before = vm.ui.value.eq
        vm.paste("GraphicEQ: 100")
        vm.cancelFit()
        assertFalse(vm.ui.value.fitting)
        answerAll()
        assertEquals(1, stops)
        assertEquals(before, vm.ui.value.eq)
    }

    @Test fun anotherStartFromOrAPlainTextStopsARunningFit() {
        vm.paste("GraphicEQ: 100")
        vm.startBlank()
        assertFalse(vm.ui.value.fitting)
        answerAll()
        assertEquals(1, stops)
        vm.paste("GraphicEQ: 100")
        vm.paste("Filter 300")
        assertFalse(vm.ui.value.fitting)
        answerAll()
        assertEquals(2, stops)
        assertEquals(listOf(300.0), fcs())
    }

    @Test fun howCloseTheFitIsComesFirstInTheMessage() {
        vm.paste("fit 100")
        answer()
        assertTrue(vm.ui.value.message!!.startsWith("Wavelet fit within 0.3 dB"), vm.ui.value.message)
    }

    @Test fun anEditMadeWhileItRunsStays() {
        vm.paste("GraphicEQ: 100")
        vm.edit(0) { it.copy(gain = 3.0) }
        val mine = vm.ui.value.eq
        answer()
        assertEquals(mine, vm.ui.value.eq)
        assertTrue(vm.ui.value.message!!.contains("changed"))
    }

    @Test fun aLaterStartFromStaysEvenWhenItChangedNothing() {
        vm.startBlank()
        val blank = fcs()
        vm.paste("GraphicEQ: 100")
        vm.startBlank()
        answerAll()
        assertEquals(blank, fcs())
    }

    @Test fun pickingABandDoesNotStopIt() {
        vm.paste("GraphicEQ: 100")
        vm.select(2)
        answer()
        assertEquals(listOf(100.0), fcs())
    }

    @Test fun aTextWithNothingInItReplacesNothingAndSaysWhy() {
        val before = vm.ui.value.eq
        vm.paste("bad")
        answer()
        assertEquals(before, vm.ui.value.eq)
        assertEquals("Wavelet curve not read: too short.", vm.ui.value.message)
        assertFalse(vm.ui.value.canUndo)
    }
}
