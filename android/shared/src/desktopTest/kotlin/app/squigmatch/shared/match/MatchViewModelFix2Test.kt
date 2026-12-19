package app.squigmatch.shared.match

import app.squigmatch.shared.EngineState
import app.squigmatch.shared.FitOutcome
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.platform.InMemorySettingsStore
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Fix round 2: additive calls are never dropped, the fit does not hold the engine lock, settings are written off the window thread. */
class MatchViewModelFix2Test {
    private val rigs = mutableListOf<Rig>()
    private val threads = mutableListOf<java.util.concurrent.ExecutorService>()
    @TempDir lateinit var dir: File
    @AfterEach fun close() { rigs.forEach { it.close() }; threads.forEach { it.shutdownNow() } }

    /** Loads wait on a gate per id, and a fit waits on [fitGate] when [fitBlocks]; settings are kept in [state] like a real engine. */
    private class GateBridge : FakeBridge() {
        val gates = ConcurrentHashMap<Int, CountDownLatch>()
        val fitGate = CountDownLatch(1)
        var fitBlocks = false
        init { state = state.copy(sides = mapOf("source" to loadedSide("S"))) }

        private fun reply(s: EngineState) = json.encodeToString(EngineState.serializer(), s)

        override fun call(fn: String, args: List<Any?>): String {
            when {
                fn == "load" -> {
                    calls += fn to args
                    val id = args[2] as Int
                    val s = state.copy(sides = mapOf("source" to loadedSide("L$id")))
                    gates[id]?.await(5, TimeUnit.SECONDS)
                    return reply(s)
                }
                fn == "set_settings" -> {
                    calls += fn to args
                    val n = Json.parseToJsonElement(args[1].toString()).jsonObject["n_bands"]!!.jsonPrimitive.int
                    state = state.copy(settings = state.settings.copy(nBands = n))
                    return reply(state)
                }
                fn == "fit" && fitBlocks -> {
                    calls += fn to args
                    val stale = state                                    // what the engine answers with: the state the fit started from
                    fitGate.await(10, TimeUnit.SECONDS)
                    state = state.copy(curves = fittedCurves())          // the engine's true state: the fit and every setting since
                    return json.encodeToString(FitOutcome.serializer(), FitOutcome(ok = true, state = stale.copy(curves = fittedCurves())))
                }
            }
            return super.call(fn, args)
        }
    }

    private fun threaded(bridge: FakeBridge): Rig {
        val ui = Executors.newSingleThreadExecutor().also { threads += it }.asCoroutineDispatcher()
        return Rig(bridge = bridge, uiDispatcher = ui, io = Dispatchers.IO).also { rigs += it }.started().also { waitFor { it.vm.indexReady } }
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 20000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(what(), "timed out")
    }

    // ---- A. additive calls are never dropped

    @Test fun twoQueuedStackAddsBothReachTheEngineInOrder() {
        val b = GateBridge().apply { gates[1] = CountDownLatch(1) }
        val r = threaded(b)
        r.on { pick(Side.Source, SearchHit(1, "A")) }
        waitFor { b.callsOf("load").size == 1 }
        r.on { stack(Side.Source, SearchHit(5, "B")) }; r.on { stack(Side.Source, SearchHit(6, "C")) }
        b.gates[1]!!.countDown()
        waitFor { b.callsOf("stack_add").size == 2 }
        assertEquals(listOf(5, 6), b.callsOf("stack_add").map { it.second[2] })
    }

    @Test fun twoQuickRemovesBothHappen() {
        val b = GateBridge().apply { gates[1] = CountDownLatch(1) }
        val r = threaded(b)
        r.on { pick(Side.Source, SearchHit(1, "A")) }
        waitFor { b.callsOf("load").size == 1 }
        r.on { stackRemove(Side.Source, 0) }; r.on { stackRemove(Side.Source, 1) }
        b.gates[1]!!.countDown()
        waitFor { b.callsOf("stack_remove").size == 2 }
        assertEquals(listOf(0, 1), b.callsOf("stack_remove").map { it.second[2] })
    }

    @Test fun aLoadThatAnotherLoadSupersededRunsButOnlyTheNewerIsShown() {
        val b = GateBridge().apply { gates[1] = CountDownLatch(1); gates[3] = CountDownLatch(1) }
        val r = threaded(b)
        r.on { pick(Side.Source, SearchHit(1, "A")) }
        waitFor { b.callsOf("load").size == 1 }
        r.on { pick(Side.Source, SearchHit(3, "C")) }
        b.gates[1]!!.countDown()                           // the older load finishes while the newer waits for its turn
        waitFor { b.callsOf("load").size == 2 }            // the newer one has started
        Thread.sleep(100)
        assertNotEquals("L1", r.vm.state!!.side("source").short, "the superseded load's result is not shown")
        b.gates[3]!!.countDown()
        waitFor { r.vm.state!!.side("source").short == "L3" && r.vm.loading.isEmpty() }
        b.calls.clear(); r.vm.onEngineRestart()
        assertEquals(listOf(3), b.callsOf("load").map { it.second[2] }, "the record is what the engine ended with")
    }

    @Test fun aStackAddQueuedBeforeALoadIsDroppedWithTheSideItBelongedTo() {
        val b = GateBridge().apply { gates[1] = CountDownLatch(1) }
        val r = threaded(b)
        r.on { pick(Side.Source, SearchHit(1, "A")) }
        waitFor { b.callsOf("load").size == 1 }
        r.on { stack(Side.Source, SearchHit(5, "B")) }         // waiting
        r.on { pick(Side.Source, SearchHit(3, "C")) }          // replaces the side: B no longer has anything to be added to
        b.gates[1]!!.countDown()
        waitFor { b.callsOf("load").size == 2 && r.vm.loading.isEmpty() }
        assertTrue(b.callsOf("stack_add").isEmpty())
    }

    // ---- B. the fit does not hold the engine lock

    @Test fun aSettingChangedDuringTheFitIsAppliedAtOnceAndKeptAfterIt() {
        val b = GateBridge().apply { fitBlocks = true }
        val r = threaded(b)
        r.on { fitEq() }
        waitFor { b.callsOf("fit").size == 1 }
        r.on { setBands(14) }
        waitFor { r.vm.state?.settings?.nBands == 14 }
        assertTrue(r.vm.fitting, "the setting applied while the fit was still running")
        val statesBefore = b.callsOf("state").size
        r.vm.refreshState()
        waitFor { b.callsOf("state").size > statesBefore }
        assertTrue(r.vm.fitting, "a state read is not held up by the fit")
        b.fitGate.countDown()
        waitFor { !r.vm.fitting && r.vm.hasFit }
        waitFor { r.vm.state?.settings?.nBands == 14 }
        assertTrue(r.vm.hasFit && r.vm.state!!.settings.nBands == 14, "both the setting and the fit result")
    }

    @Test fun aFitWithNothingElseGoingOnAppliesItsOwnStateWithoutAnExtraRead() {
        val b = GateBridge().apply { fitBlocks = true }
        val r = threaded(b)
        r.on { fitEq() }
        waitFor { b.callsOf("fit").size == 1 }
        val states = b.callsOf("state").size
        b.fitGate.countDown()
        waitFor { !r.vm.fitting && r.vm.hasFit }
        Thread.sleep(100)
        assertEquals(states, b.callsOf("state").size)
    }

    @Test fun stoppingTheFitIsNotQueuedBehindIt() {
        val b = GateBridge().apply { fitBlocks = true }
        val r = threaded(b)
        r.on { fitEq() }
        waitFor { b.callsOf("fit").size == 1 }
        r.on { stopFit() }
        waitFor { b.callsOf("stop").size == 1 }
        b.fitGate.countDown()
    }

    // ---- C. settings are written off the calling thread

    @Test fun aChangeIsVisibleAtOnceAndWrittenByTheWriter() {
        val store = InMemorySettingsStore()
        val queued = mutableListOf<Runnable>()
        val repo = SettingsRepository(store, Executor { queued += it })
        repo.update { it.copy(defaults = it.defaults.copy(bands = 12)) }
        assertEquals(12, repo.settings.value.defaults.bands)
        assertFalse(store.contains("default_bands"), "not written on the calling thread")
        queued.forEach { it.run() }
        assertEquals(12, store.getInt("default_bands"))
    }

    @Test fun writesLandInTheOrderTheyWereMade() {
        val store = InMemorySettingsStore()
        val repo = SettingsRepository(store, Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } })
        for (n in 1..30) repo.update { it.copy(defaults = it.defaults.copy(bands = n)) }
        repo.flush()
        assertEquals(30, store.getInt("default_bands"))
    }

    @Test fun flushingWaitsForTheQueuedWrites() {
        val file = File(dir, "settings.json")
        val repo = DesktopSettingsFiles(file).appSettings()
        repo.update { it.copy(theme = "dark") }
        repo.flush()
        assertTrue("dark" in file.readText())
        assertEquals("dark", SettingsRepository(DesktopSettingsFiles(file).open(SettingsRepository.PREFS)).settings.value.theme)
    }

    @Test fun theViewModelFlushesItsSettingsWhenAsked() {
        val store = InMemorySettingsStore()
        val repo = SettingsRepository(store, Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } })
        val r = Rig(store = store, repo = repo).also { rigs += it }
        r.vm.setDefaultBands(21)
        assertEquals(21, r.vm.defaults.bands, "read at once")
        r.vm.flushSettings()
        assertEquals(21, store.getInt("default_bands"))
    }
}
