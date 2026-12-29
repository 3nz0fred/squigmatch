package app.squigmatch.shared.compare

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The comparison outlives the engine, and "Last comparison" is only lost by the user's own doing. */
class CompareRestartTest {
    /**
     * An engine that holds a comparison in memory and saved sets on disk. After [kill] the next call finds it dead: the
     * memory is empty, and the view model is told before that call runs (the order SidecarBridge keeps).
     */
    private class FakeEngine : EngineBridge {
        var curves = listOf<CmpCurve>()
        var smoothing = 0.0
        /** "Last comparison" as saved; null when there is none. */
        var saved: CmpState? = null
        var loadFails = false
        var indexFails = false
        @Volatile private var dead = false
        var onRestart: () -> Unit = {}
        val calls = mutableListOf<String>()
        private var next = 0
        /** What this worker has loaded: a new one knows no index ids and no target list. */
        private val indexes = mutableSetOf<String>()
        private val targetLists = mutableSetOf<String>()
        /** The Match tab loaded this index before anything reached Compare. */
        fun loadedByMatch(kind: String) { indexes += kind }

        fun kill() { dead = true }

        private fun state() = CmpState(curves = curves, smoothingOct = smoothing, count = curves.size, cap = 10)
        private fun encode(s: CmpState) = EngineJson.json.encodeToString(CmpState.serializer(), s)
        private fun add(kind: String, label: String): String {
            next++
            curves = curves + CmpCurve("c$next", kind = kind, label = label, colour = "#5AA9FF")
            return encode(state())
        }

        @Synchronized
        override fun call(fn: String, args: List<Any?>): String {
            if (dead) {
                dead = false; curves = emptyList(); smoothing = 0.0; indexes.clear(); targetLists.clear()
                onRestart()
            }
            calls += fn
            return when (fn) {
                "load_index" -> { if (indexFails) throw Engine.EngineError("offline"); indexes += args[0] as String; """{"count":1}""" }
                "target_curves" -> { targetLists += args[0] as String; """[{"id":0,"label":"Harman","name":"Harman"}]""" }
                "cmp_add_target" -> {
                    if (args[1] !in targetLists) throw Engine.EngineError("That target curve is not in the list any more: open the list again.")
                    add("target", "Harman")
                }
                "cmp_share" -> """{"code":${kotlinx.serialization.json.JsonPrimitive(encode(state()))}}"""
                "cmp_import_share" -> {
                    val incoming = EngineJson.json.decodeFromString(CmpState.serializer(), args[0] as String).curves.filter { it.kind != "local" }
                    curves = if (args[1] == "replace") incoming else curves + incoming.filter { c -> curves.none { it.label == c.label } }
                    EngineJson.json.encodeToString(CmpImport.serializer(), CmpImport(state = state()))
                }
                "cmp_get" -> encode(state())
                "cmp_render" -> EngineJson.json.encodeToString(CmpRender.serializer(), CmpRender())
                "cmp_add" -> {
                    if (args[0] !in indexes) throw Engine.EngineError("no such entry (the index may have been rebuilt; search again)")
                    add("measurement", "Model ${args[1].toString().filter { it.isDigit() }}")
                }
                "cmp_add_local" -> add("local", args[0] as String)
                "cmp_remove" -> { curves = curves.filterNot { it.id == args[0] }; encode(state()) }
                "cmp_clear" -> { curves = emptyList(); encode(state()) }
                "cmp_set" -> {
                    val patch = EngineJson.json.parseToJsonElement(args[0] as String).jsonObject
                    patch["smoothing_oct"]?.let { smoothing = it.jsonPrimitive.doubleOrNull!! }
                    patch["curves"]?.jsonObject?.forEach { (id, change) ->
                        require(curves.any { it.id == id }) { "no curve $id" }
                        val c = change.jsonObject
                        curves = curves.map { old ->
                            if (old.id != id) old else old.copy(
                                offsetDb = c["offset_db"]?.jsonPrimitive?.doubleOrNull ?: old.offsetDb,
                                colour = c["colour"]?.jsonPrimitive?.contentOrNull ?: old.colour,
                                hidden = c["hidden"]?.jsonPrimitive?.booleanOrNull ?: old.hidden,
                            )
                        }
                    }
                    encode(state())
                }
                "cmp_sets_list" -> if (saved == null) "[]" else """[{"id":"last","name":"$LAST_SET_NAME","created":1766500000.25,"updated":1766500001.5,"curves":${saved!!.count}}]"""
                "cmp_sets_save" -> {
                    if (curves.isEmpty()) throw Engine.EngineError("There is nothing to save.")
                    saved = state()
                    """{"id":"last","name":"${args[0]}","created":1766500000.25,"updated":1766500002.0,"curves":${curves.size}}"""
                }
                "cmp_sets_delete" -> { saved = null; "[]" }
                "cmp_sets_load" -> {
                    if (loadFails) throw Engine.EngineError("offline")
                    val set = saved!!
                    curves = set.curves.filter { it.kind != "local" }
                    smoothing = set.smoothingOct
                    val notes = set.curves.filter { it.kind == "local" }.map { "'${it.label}' was a local file and is not in the saved set." }
                    EngineJson.json.encodeToString(CmpImport.serializer(), CmpImport(notes = notes, state = state()))
                }
                else -> "{}"
            }
        }
    }

    private val engine = FakeEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val vm = SharedCompareViewModel(Engine(engine), scope, Dispatchers.Unconfined)
        .also { engine.onRestart = it::onEngineRestart }

    @AfterEach fun stop() = scope.cancel()

    private fun add(id: Int) = vm.addEntry("iem", id, 0, "Model $id")
    private fun settle() = Thread.sleep(2_200)   // past the save delay
    private fun labels(curves: List<CmpCurve>?) = curves?.map { it.label }
    private fun shown() = labels(vm.ui.value.state?.curves)

    private fun aSavedComparison() {
        engine.saved = CmpState(curves = listOf(CmpCurve("s1", label = "Old A"), CmpCurve("s2", label = "Old B")), count = 2)
    }

    @Test fun aRestartThenASmoothingChangeKeepsTheComparison() {
        vm.ensureStarted(); add(1); add(2)
        vm.setOffset("c1", 3.0)
        engine.kill()                                   // before the offset was saved
        vm.setSmoothing(1.0 / 6)
        assertEquals(listOf("Model 1", "Model 2"), labels(engine.curves))
        assertEquals(3.0, engine.curves[0].offsetDb)
        assertEquals(1.0 / 6, engine.smoothing, 1e-5)
        assertEquals(listOf("Model 1", "Model 2"), shown())
        settle()
        assertEquals(listOf("Model 1", "Model 2"), labels(engine.saved?.curves))
        assertEquals(3.0, engine.saved?.curves?.first()?.offsetDb)
    }

    @Test fun aRestartFoundByThePendingSaveKeepsTheComparison() {
        vm.ensureStarted(); add(1)
        vm.setOffset("c1", 2.0)
        engine.kill()
        settle()                                        // the delayed save is the call that finds the engine dead
        assertEquals(listOf("Model 1"), labels(engine.curves))
        assertEquals(2.0, engine.saved?.curves?.single()?.offsetDb)
    }

    @Test fun aRestartFoundByAnAddBringsTheComparisonBackFirst() {
        vm.ensureStarted(); add(1); add(2)
        engine.kill()
        add(3)
        assertEquals(listOf("Model 1", "Model 2", "Model 3"), labels(engine.curves))
        assertEquals(listOf("Model 1", "Model 2", "Model 3"), shown())
        settle()
        assertEquals(3, engine.saved?.count)
    }

    @Test fun aRemovalJustBeforeARestartStaysRemoved() {
        vm.ensureStarted(); add(1); add(2)
        vm.remove("c1")
        engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertEquals(listOf("Model 2"), labels(engine.curves))
    }

    @Test fun anAddAfterAFailedRestoreDoesNotReplaceTheSavedComparison() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        assertTrue(vm.ui.value.unrestored)
        add(9)
        vm.setSmoothing(1.0 / 3)
        settle()
        assertEquals(listOf("Old A", "Old B"), labels(engine.saved?.curves))
        vm.remove("c1")
        settle()
        assertEquals(listOf("Old A", "Old B"), labels(engine.saved?.curves), "removing the new curve does not delete the old set")
    }

    @Test fun anAddAfterAFailedRestoreRestoresFirstWhenItCan() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        engine.loadFails = false
        add(9)
        assertEquals(listOf("Old A", "Old B", "Model 9"), labels(engine.curves))
        assertFalse(vm.ui.value.unrestored)
    }

    @Test fun tryingAgainBringsTheSavedComparisonBack() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        engine.loadFails = false
        vm.retryRestore()
        assertFalse(vm.ui.value.unrestored)
        assertEquals(listOf("Old A", "Old B"), shown())
    }

    @Test fun startingANewComparisonIsSavedOverTheOldOne() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        add(9)
        vm.startNewComparison()
        settle()
        assertEquals(listOf("Model 9"), labels(engine.saved?.curves))
    }

    @Test fun anAddBeforeTheTabWasEverOpenedKeepsTheSavedCurves() {
        aSavedComparison()
        engine.loadedByMatch("iem")
        add(9)                                          // handed over from Match
        settle()
        assertEquals(listOf("Old A", "Old B", "Model 9"), labels(engine.saved?.curves))
    }

    @Test fun aFailedRestoreAfterARestartKeepsTheSavedSet() {
        vm.ensureStarted(); add(1); add(2)
        settle()
        engine.loadFails = true; engine.kill()
        vm.setSmoothing(1.0 / 3)
        settle()
        assertEquals(listOf("Model 1", "Model 2"), labels(engine.saved?.curves))
        assertTrue(vm.ui.value.unrestored)
        engine.loadFails = false
        vm.retryRestore()
        assertEquals(listOf("Model 1", "Model 2"), shown())
    }

    @Test fun onlyTheUsersOwnClearDeletesTheSavedSet() {
        vm.ensureStarted(); add(1)
        settle()
        vm.clear()
        settle()
        assertNull(engine.saved)
    }

    @Test fun aComparisonThatIsEmptyForAnotherReasonDeletesNothing() {
        engine.saved = CmpState(curves = listOf(CmpCurve("s1", kind = "local", label = "My measurement")), count = 1)
        vm.ensureStarted()                              // a local file is not restored
        vm.setSmoothing(1.0 / 3)
        settle()
        assertEquals(listOf("My measurement"), labels(engine.saved?.curves))
        assertTrue(vm.ui.value.message.orEmpty().contains("My measurement"), vm.ui.value.message)
    }

    @Test fun localCurvesLostInARestartAreNamed() {
        vm.ensureStarted(); add(1); vm.addLocal("My rig L", "20 0")
        engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertEquals(listOf("Model 1"), labels(engine.curves))
        assertTrue(vm.ui.value.message.orEmpty().contains("My rig L"), vm.ui.value.message)
    }

    private fun message() = vm.ui.value.message.orEmpty()

    @Test fun tryingAgainKeepsTheCurvesAddedSinceTheRestoreFailed() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        add(9)
        engine.loadFails = false
        vm.retryRestore()
        assertEquals(listOf("Old A", "Old B", "Model 9"), shown())
        settle()
        assertEquals(listOf("Old A", "Old B", "Model 9"), labels(engine.saved?.curves))
    }

    @Test fun aRestartAfterAFailedRestoreNamesTheAddedCurvesItCannotKeep() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        add(9)
        engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertTrue(vm.ui.value.unrestored)
        assertTrue(message().contains("still saved"), message())
        assertTrue(message().contains("Model 9"), message())
    }

    @Test fun aRestartThatRestoresNamesTheCurvesAddedWhileNothingCouldBeSaved() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        add(9)
        engine.loadFails = false; engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertEquals(listOf("Old A", "Old B"), shown())
        assertTrue(message().contains("Model 9"), message())
        assertTrue(message().contains("had not been saved"), message())
        assertFalse(message().contains("own files"), message())
    }

    @Test fun aLostLocalFileIsStillCalledYourOwnFile() {
        vm.ensureStarted(); vm.addLocal("My rig L", "20 0")
        engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertTrue(message().contains("own files"), message())
    }

    @Test fun aRestartReloadsTheIndexAndTheTargetListCompareWasUsing() {
        vm.ensureStarted()
        vm.setAddKind("headphone")
        vm.loadTargets()
        engine.kill()
        vm.setSmoothing(1.0 / 3)
        vm.addEntry("headphone", 1, 0, "Model 1")
        vm.addTarget("headphone", vm.ui.value.targets!!.first())
        assertEquals(listOf("Model 1", "Harman"), labels(engine.curves))
        assertTrue(vm.ui.value.pending.isEmpty(), vm.ui.value.pending.toString())
    }

    @Test fun anIndexThatCouldNotBeReloadedIsAskedForAgain() {
        vm.ensureStarted()
        engine.indexFails = true; engine.kill()
        vm.setSmoothing(1.0 / 3)
        assertFalse(vm.ui.value.indexReady)
        engine.indexFails = false
        vm.search("Model")
        settle()
        assertTrue(vm.ui.value.indexReady)
    }

    @Test fun openingASetWhileUnrestoredAsksBeforeItReplacesTheLastComparison() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        engine.loadFails = false
        vm.openSet("other")
        assertTrue(vm.ui.value.setsConfirm != null)
        assertTrue(vm.ui.value.unrestored)
        settle()
        assertEquals(listOf("Old A", "Old B"), labels(engine.saved?.curves))
        vm.confirmSets()
        assertFalse(vm.ui.value.unrestored)
    }

    @Test fun replacingFromAShareCodeWhileUnrestoredAsksFirst() {
        aSavedComparison(); engine.loadFails = true
        vm.ensureStarted()
        val code = EngineJson.json.encodeToString(CmpState.serializer(), CmpState(curves = listOf(CmpCurve("x", label = "Shared"))))
        vm.importShare(code, replace = true)
        settle()
        assertEquals(listOf("Old A", "Old B"), labels(engine.saved?.curves))
        vm.cancelSetsConfirm()
        vm.importShare(code, replace = true)
        vm.confirmSets()
        settle()
        assertEquals(listOf("Shared"), labels(engine.saved?.curves))
    }

    @Test fun aRestartBeforeTheTabWasUsedDoesNothing() {
        vm.onEngineRestart()
        assertTrue(engine.calls.isEmpty())
    }
}
