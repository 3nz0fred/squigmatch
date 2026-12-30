package app.squigmatch.shared.compare

import app.squigmatch.shared.Engine
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SharedCompareViewModelTest {
    private class FakeBridge : EngineBridge {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        var state = CmpState(
            curves = listOf(CmpCurve("c1", label = "Blessing 2", colour = "#5AA9FF", rig = "711")),
            count = 1, cap = 10,
        )
        val sim = SimilarResult(
            freqs = listOf(20f, 1000f, 20000f),
            base = SimilarBase("Blessing 2", "Adri-N", "711", listOf(0f, 0f, 0f)),
            checked = 12,
            similar = List(12) { i ->
                SimilarRow(id = i + 1, model = "Model $i", reviewer = "Rev", rig = "711", rms = 0.5 + i * 0.1,
                    curve = listOf(0f, 0f, 0f), eq = listOf(0f, 0f, 0f), bands = 8, residual = 0.1)
            },
        )
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            return when (fn) {
                "load_index" -> """{"count":50}"""
                "cmp_get", "cmp_ref_set", "cmp_set" -> EngineJson.json.encodeToString(CmpState.serializer(), state)
                "cmp_render" -> EngineJson.json.encodeToString(CmpRender.serializer(), CmpRender(freqs = listOf(20f, 20000f)))
                "cmp_sets_list" -> "[]"
                "find_similar" -> EngineJson.json.encodeToString(SimilarResult.serializer(), sim)
                "find_similar_progress" -> EngineJson.json.encodeToString(
                    SimilarProgressDto.serializer(),
                    SimilarProgressDto(running = false, fraction = 1.0, stage = "Done.", log = listOf("Done."), checked = 12, total = 12),
                )
                "find_similar_stop" -> """{"stopped":true}"""
                "cmp_add_local" -> {
                    require(args[1] != "invalid") { "Bad data" }
                    state = state.copy(curves = state.curves + CmpCurve(args.first().toString()), count = state.count + 1)
                    EngineJson.json.encodeToString(CmpState.serializer(), state)
                }
                "cmp_add" -> {
                    val added = CmpState(
                        curves = state.curves + CmpCurve("c2", model = "Model 0", label = "Model 0 — Rev", reviewer = "Rev", rig = "711"),
                        count = state.count + 1, cap = 10,
                    )
                    EngineJson.json.encodeToString(CmpState.serializer(), added)
                }
                else -> "[]"
            }
        }
    }

    @Test fun importKeepsGoodFilesOnBothSidesOfAnError() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bridge = FakeBridge()
        val vm = SharedCompareViewModel(Engine(bridge), scope, Dispatchers.Unconfined)
        try {
            vm.ensureStarted()
            vm.importFiles(listOf("first", "invalid", "last").map { OpenResult.Picked(PickedText("$it.txt", it)) })
            assertEquals(listOf("c1", "first", "last"), bridge.state.curves.map { it.id })
            assertTrue(vm.ui.value.message.orEmpty().contains("invalid.txt"))
        } finally { scope.cancel() }
    }

    @Test fun findSimilarInitializesTop5EnforcesMax10AndClears() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bridge = FakeBridge()
        val vm = SharedCompareViewModel(Engine(bridge), scope, Dispatchers.Unconfined)
        try {
            vm.ensureStarted()
            vm.findSimilar()
            val res = vm.ui.value.similarResult
            assertNotNull(res)
            assertEquals(12, res!!.similar.size)
            assertEquals(5, vm.ui.value.similarShown.size)

            // Toggle row 1 off, then fill up to 10 max
            vm.toggleSimilarShown(1)
            assertEquals(4, vm.ui.value.similarShown.size)
            (6..12).forEach { vm.toggleSimilarShown(it) }
            assertEquals(MAX_SIMILAR_SHOWN, vm.ui.value.similarShown.size)
            assertTrue(vm.ui.value.message?.contains("Up to $MAX_SIMILAR_SHOWN") == true)

            vm.clearSimilar()
            assertNull(vm.ui.value.similarResult)
            assertTrue(vm.ui.value.similarShown.isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun setTiltCallsCmpRefSetWithTypedValue() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bridge = FakeBridge()
        val vm = SharedCompareViewModel(Engine(bridge), scope, Dispatchers.Unconfined)
        try {
            vm.ensureStarted()
            vm.setTilt("tilt_db_oct", -0.8)
            val call = bridge.calls.lastOrNull { it.first == "cmp_ref_set" }
            assertNotNull(call)
            assertTrue(call!!.second.first().toString().contains("-0.80"))
        } finally { scope.cancel() }
    }

    @Test fun findSimilarCustomScopeFetchOnlineAndUseAsTarget() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bridge = FakeBridge()
        val vm = SharedCompareViewModel(Engine(bridge), scope, Dispatchers.Unconfined)
        try {
            vm.ensureStarted()
            vm.setSimilarScope("band")
            assertEquals("bass", vm.ui.value.similarRange)
            vm.setSimilarCustomRange(80.0, 400.0)
            vm.setSimilarFetchOnline(false)
            vm.findSimilar()
            val simCall = bridge.calls.lastOrNull { it.first == "find_similar" }
            assertNotNull(simCall)
            assertEquals("custom", simCall!!.second[3])
            assertEquals(80.0, simCall.second[6])
            assertEquals(400.0, simCall.second[7])
            assertEquals(false, simCall.second[8])
            assertEquals(listOf("Done."), vm.ui.value.similarLog)

            var handedOff: Pair<String, String>? = null
            val row = vm.ui.value.similarResult!!.similar.first()
            vm.useSimilarAsTarget(row) { id, side -> handedOff = id to side }
            assertEquals("c2" to "target", handedOff)
        } finally { scope.cancel() }
    }
}
