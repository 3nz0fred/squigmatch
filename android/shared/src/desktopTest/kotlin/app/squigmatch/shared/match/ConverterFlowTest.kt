package app.squigmatch.shared.match

import app.squigmatch.shared.Engine
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The rig converter import the desktop's "Load converter..." runs: the same steps and acknowledgement as Android's loader. */
class ConverterFlowTest {
    /** Answers `rig_converter_import` the way the engine does: refuses an unacknowledged valid file with "confirm", a broken one with its own words. */
    private class ConverterBridge(val valid: Boolean = true) : app.squigmatch.shared.EngineBridge {
        val imports = mutableListOf<Pair<String, Boolean>>()
        override fun call(fn: String, args: List<Any?>): String {
            check(fn == "rig_converter_import") { "unexpected call $fn" }
            val acknowledged = args[1] as Boolean
            imports += (args[0] as String) to acknowledged
            if (!valid) throw Engine.EngineError("That file is not a rig converter.")
            if (!acknowledged) throw Engine.EngineError("Read the note about rig conversion and confirm before the converter is used.")
            return """{"installed":true,"source":"test.json","acknowledged":true}"""
        }
    }

    private fun flow(bridge: ConverterBridge, picker: FakePicker, changed: () -> Unit = {}) = ConverterFlow(Engine(bridge), picker, Dispatchers.Unconfined, changed)

    @Test fun buildingDoesNotInstallUntilAccepted() = runBlocking {
        val calls = mutableListOf<String>()
        val engine = Engine(object : app.squigmatch.shared.EngineBridge {
            override fun call(fn: String, args: List<Any?>): String {
                calls += fn
                if (fn == "rig_converter_derive") return """{"source":"median","pairs":4}"""
                check(fn == "rig_converter_import" && args.last() == true)
                return """{"installed":true}"""
            }
        })
        val flow = ConverterFlow(engine, FakePicker(), Dispatchers.Unconfined) {}
        flow.build("a", "b")
        assertEquals("median", flow.summary)
        flow.cancel()
        flow.accept()
        assertEquals(1, calls.size)
        flow.build("a", "b")
        flow.accept()
        assertEquals("rig_converter_import", calls.last())
    }

    @Test fun aValidFileAsksForTheAcknowledgementThenInstallsItAndTellsThePage() = runBlocking {
        val bridge = ConverterBridge(); val picker = FakePicker().apply { nextText = PickedText("c.json", "{...}") }
        var changed = 0
        val f = flow(bridge, picker) { changed++ }
        f.pick()
        assertEquals(listOf("Load a rig converter"), picker.opened.map { it.first })
        assertEquals("{...}", f.waiting, "validated without the acknowledgement, now waiting for it")
        assertEquals(listOf("{...}" to false), bridge.imports)
        assertEquals(0, changed, "nothing is installed before the user says so")
        f.accept()
        assertEquals(listOf("{...}" to false, "{...}" to true), bridge.imports)
        assertNull(f.waiting); assertNull(f.error)
        assertEquals(1, changed)
    }

    @Test fun cancellingTheAcknowledgementInstallsNothing() = runBlocking {
        val bridge = ConverterBridge(); val f = flow(bridge, FakePicker().apply { nextText = PickedText("c.json", "x") })
        f.pick(); f.cancel(); f.accept()
        assertNull(f.waiting)
        assertEquals(listOf("x" to false), bridge.imports)
    }

    @Test fun aBrokenFileIsExplainedAndNeverAsksForTheAcknowledgement() = runBlocking {
        val f = flow(ConverterBridge(valid = false), FakePicker().apply { nextText = PickedText("c.json", "nope") })
        f.pick()
        assertNull(f.waiting)
        assertEquals("That file is not a rig converter.", f.error)
        f.dismissError(); assertNull(f.error)
    }

    @Test fun aCancelledPickIsSilentAndAFailedReadSaysSo() = runBlocking {
        val bridge = ConverterBridge(); val picker = FakePicker()
        val f = flow(bridge, picker)
        f.pick()
        assertNull(f.error); assertNull(f.waiting); assertTrue(bridge.imports.isEmpty(), "the engine was not asked")
        picker.nextOpen = OpenResult.Failed("denied")
        f.pick()
        assertEquals("Could not read that file.", f.error)
        assertFalse(bridge.imports.isNotEmpty())
    }

    @Test fun theWordingIsAndroidsAndOnlyTheConfirmRefusalNeedsTheAcknowledgement() {
        assertTrue(CONVERTER_ACK_FALLBACK.contains("average difference between two rigs"))
        assertEquals("I understand, use it", CONVERTER_ACK_BUTTON)
        assertTrue(needsAcknowledgement("Read the note and CONFIRM first."))
        assertFalse(needsAcknowledgement("not a converter")); assertFalse(needsAcknowledgement(null))
    }
}
