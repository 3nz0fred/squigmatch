package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The band colour schemes come from the engine's file; the editor only shows them. */
class BandColourSchemesTest {
    private val calls = mutableListOf<List<Any?>>()
    private var refuse: String? = null
    private var answer = reply("Mine", "#112233")

    private fun reply(scheme: String, first: String) =
        """{"scheme":"$scheme","names":["Sunrise","Mine","Custom"],""" +
            """"stops":{"Sunrise":["#5B3FD6"],"Mine":["$first","#445566"],"Custom":["#000000","#FFFFFF"]},"editing":["$first","#445566"]}"""

    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            calls += listOf<Any?>(fn) + args
            refuse?.let { throw Engine.EngineError(it) }
            return if (fn == "band_colours_preview") """{"colours":["#010101","#020202"]}""" else answer
        }
    })

    private fun editor() = SharedEqEditorViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)

    @Test fun theSchemesAndTheOneInUseComeFromTheEngine() {
        val vm = editor()
        vm.loadColours()
        assertEquals("Mine", vm.ui.value.colourScheme)
        assertEquals(listOf("Sunrise", "Mine", "Custom"), vm.ui.value.colours.keys.toList())
        assertEquals(listOf("#112233", "#445566"), vm.ui.value.editingStops)
        answer = reply("Sunrise", "#112233")
        vm.chooseScheme("Sunrise")
        assertEquals(listOf<Any?>("band_colours_choose", "Sunrise"), calls.last())
        assertEquals("Sunrise", vm.ui.value.colourScheme)
    }

    @Test fun savingAndDeletingSayWhetherTheyWorked() {
        val vm = editor()
        vm.loadColours()
        var error: String? = "not called"
        answer = reply("Mine", "#AABBCC")
        vm.saveScheme("Mine", listOf("#AABBCC", "#445566")) { error = it }
        assertNull(error)
        assertEquals(listOf<Any?>("band_colours_save", "Mine", """["#AABBCC","#445566"]"""), calls.last())
        assertEquals("#AABBCC", vm.ui.value.colours.getValue("Mine").first())
        refuse = "“Ocean” is a built-in scheme: choose another name"
        vm.saveScheme("Ocean", listOf("#AABBCC", "#445566")) { error = it }
        assertNotNull(error)
        assertEquals(error, vm.ui.value.message)
        refuse = null
        vm.deleteScheme("Mine") { error = it }
        assertNull(error)
        assertEquals(listOf<Any?>("band_colours_delete", "Mine"), calls.last())
    }

    @Test fun anEngineWithNoAnswerKeepsTheBuiltIns() {
        answer = "{}"
        val vm = editor()
        vm.loadColours()
        assertEquals(EQ_BUILTIN_SCHEMES.keys.toList(), vm.ui.value.colours.keys.toList())
        vm.chooseScheme("Ocean")
        assertEquals("Ocean", vm.ui.value.colourScheme)
    }

    @Test fun theRampIsTheEnginesAndGoesByFrequency() = runBlocking {
        val ramp = editor().colourRamp(listOf("#112233", "#445566"), 2, light = true)
        assertEquals(listOf(0xFF010101L, 0xFF020202L), ramp)
        assertEquals(listOf<Any?>("band_colours_preview", """["#112233","#445566"]""", 2, true), calls.last())
        assertNull(editor().colourRamp(listOf("#112233"), 5, light = false), "a ramp of the wrong length is not used")
        assertEquals(listOf(30L, 10L, 20L), eqColoursByRank(listOf(10L, 20L, 30L), listOf(8000.0, 100.0, 1000.0)))
        assertTrue(eqColoursByRank(emptyList(), emptyList()).isEmpty())
    }
}
