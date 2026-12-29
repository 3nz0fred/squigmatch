package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.presets.SharedPresetsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The editor and presets hold 12 filters: they say so. Everything that plays or writes asks for the whole fit. */
class FitLimitTest {
    private val cut = "The fit has 18 filters; the editor kept the 12 strongest."
    private val asked = mutableListOf<List<Any?>>()
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "eq_from_fit" -> {
                asked += args
                """{"preamp":-3,"bands":[{"type":"PK","fc":1000,"gain":2,"q":1,"enabled":true}],"warnings":["$cut"],"filters":18}"""
            }
            "presets_save" -> """{"id":1,"name":"${args[0]}"}"""
            "presets_list" -> "[]"
            else -> "{}"
        }
    })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun theEditorShowsTheCutWarning() {
        val vm = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined)
        vm.loadFromFit("iem")
        assertTrue(vm.ui.value.message!!.contains(cut), vm.ui.value.message)
        assertEquals(listOf<Any?>("iem"), asked.single())
    }

    @Test fun savingAPresetShowsTheCutWarning() {
        val vm = SharedPresetsViewModel(engine, scope, Dispatchers.Unconfined)
        var told = ""
        vm.saveFromFit("iem", "Mine", "iem") { _, message -> told = message }
        assertTrue(told.contains("Mine") && told.contains(cut), told)
    }

    @Test fun outputsAskForTheWholeFit() {
        engine.eqFromFitFull("headphone")
        assertEquals(listOf<Any?>("headphone", true), asked.single())
    }
}
