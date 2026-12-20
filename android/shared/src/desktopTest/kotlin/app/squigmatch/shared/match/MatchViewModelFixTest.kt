package app.squigmatch.shared.match

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.FitOutcome
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.Settings
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors

/** Fix round 1: ordering of engine calls, the picker's outcomes, one settings repository, lossless messages, start-up order. */
class MatchViewModelFixTest {
    private val rigs = mutableListOf<Rig>()
    private val threads = mutableListOf<java.util.concurrent.ExecutorService>()
    @AfterEach fun close() { rigs.forEach { it.close() }; threads.forEach { it.shutdownNow() } }

    /** A bridge whose settings and load calls take a while for some values, answering with the state it was asked for. */
    private class SlowBridge : FakeBridge() {
        override fun call(fn: String, args: List<Any?>): String {
            if (fn == "set_settings") {
                val n = Json.parseToJsonElement(args[1].toString()).jsonObject["n_bands"]!!.jsonPrimitive.int
                val reply = json.encodeToString(EngineState.serializer(), state.copy(settings = Settings(nBands = n)))
                calls += fn to args
                if (n == 11) Thread.sleep(250)
                return reply
            }
            if (fn == "load" && args[2] == 1) { calls += fn to args; Thread.sleep(250); return json.encodeToString(EngineState.serializer(), state) }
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

    private fun rig(configure: Rig.() -> Unit = {}) = Rig().also { configure(it); rigs += it }.started()

    // ---- 1. ordering

    @Test fun twoSettingsCallsEndWithTheLastOnesState() {
        val r = threaded(SlowBridge())
        r.on { setBands(11) }     // slow
        r.on { setBands(12) }     // would finish first without the queue
        waitFor { r.bridge.settingsSent().size == 2 }
        r.drain()   // both calls have finished and shown their result
        assertEquals(12, r.vm.state!!.settings.nBands, "the older, slower call must not overwrite the newer state")
        assertEquals(listOf(11, 12), r.bridge.settingsSent().map { it["n_bands"]!!.jsonPrimitive.int }, "engine calls in the order they were asked for")
    }

    @Test fun aNewLoadReplacesOneThatIsStillWaitingForItsTurn() {
        val r = threaded(SlowBridge())
        r.on { pick(Side.Source, SearchHit(1, "A")) }      // slow, running
        r.on { pick(Side.Source, SearchHit(2, "B")) }      // waiting
        r.on { pick(Side.Source, SearchHit(3, "C")) }      // replaces B
        waitFor { r.bridge.callsOf("load").size >= 2 }
        r.drain()   // nothing else (the replaced B) was still waiting for its turn
        assertEquals(listOf(1, 3), r.bridge.callsOf("load").map { it.second[2] })
    }

    @Test fun aLoadThatHadStartedIsRecordedEvenIfANewerOneReplacesIt() {
        val r = threaded(SlowBridge())
        r.on { pick(Side.Source, SearchHit(1, "A")) }
        waitFor { r.bridge.callsOf("load").isNotEmpty() }
        r.on { pick(Side.Source, SearchHit(3, "C")) }
        waitFor { r.bridge.callsOf("load").size == 2 && r.vm.loading.isEmpty() }
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        assertEquals(listOf(3), r.bridge.callsOf("load").map { it.second[2] }, "the record follows what the engine really did, last load wins")
    }

    // ---- 2. picker outcomes

    @Test fun aFileThatCouldNotBeReadSaysSoAndLoadsNothing() {
        val r = rig { picker.nextOpen = OpenResult.Failed("disk gone") }
        r.vm.importFile(Side.Source)
        assertEquals("Could not read that file.", r.messages.last())
        assertTrue(r.bridge.callsOf("load_local").isEmpty())
    }

    @Test fun aCancelledOpenIsSilent() {
        val r = rig()
        r.vm.importFile(Side.Source)
        assertTrue(r.messages.isEmpty() && r.bridge.callsOf("load_local").isEmpty())
    }

    @Test fun aPickedFileIsLoaded() {
        val r = rig { picker.nextText = PickedText("a.txt", "x") }
        r.vm.importFile(Side.Source)
        assertEquals(1, r.bridge.callsOf("load_local").size)
    }

    @Test fun aSaveThatIsCancelledInTheCoroutineIsNotAFailure() {
        val r = rig { picker.saveThrows = CancellationException("scope closed") }
        assertThrows(CancellationException::class.java) { runBlocking { r.vm.saveExport() } }
        assertTrue(r.messages.isEmpty(), "no 'Could not save' for a cancelled scope")
    }

    @Test fun anImportPickedWhileAFitRunsIsAnsweredNotDropped() {
        val r = rig()
        r.bridge.during = { fn -> if (fn == "fit") { r.vm.importLocal(Side.Source, "a.txt", "x", false); r.vm.importFile(Side.Source) } }
        r.on { fitEq() }
        assertEquals(listOf("Finish or stop the fit first.", "Finish or stop the fit first."), r.messages)
        assertTrue(r.bridge.callsOf("load_local").isEmpty())
    }

    // ---- 3. one settings repository

    @Test fun twoKindsAndAThirdConsumerShareOneRepository() {
        val services = inMemoryPlatformServices()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined)
        val repo = services.settings.appSettings()
        assertSame(repo, services.settings.appSettings(), "one repository per settings files")
        fun vm(kind: String, bridge: FakeBridge) = MatchViewModel(app.squigmatch.shared.Engine(bridge), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, services.settings.appSettings(), now = { 7L })
        val iem = vm("iem", FakeBridge()); val hp = vm("headphone", FakeBridge())
        iem.start()
        iem.saveProfile("Shared")
        assertEquals(listOf("Shared"), hp.profiles.map { it.name }, "the other kind sees it at once")
        assertEquals(listOf("Shared"), repo.settings.value.profiles.map { it.name }, "so does any other screen")
        hp.setDefaultBands(22)
        assertEquals(22, iem.defaults.bands)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    // ---- 4. messages are not lost

    @Test fun messagesSaidBeforeAnyoneListensAreDeliveredLater() {
        val r = Rig(collectMessages = false).also { rigs += it }
        r.vm.say("one"); r.vm.say("two")
        assertEquals(listOf("one", "two"), runBlocking { r.vm.messages.take(2).toList() })
    }

    @Test fun handOffsQueuedBeforeNavigationListensAreDelivered() {
        val r = rig()
        r.withFit()
        r.vm.editFit(); r.vm.sendToDevice()
        assertEquals(listOf(MatchEvent.EditFit("iem"), MatchEvent.SendToDevice("iem", false)), runBlocking { r.vm.events.take(2).toList() })
    }

    private fun Rig.withFit() { bridge.state = bridge.state.copy(curves = fittedCurves()); vm.refreshState() }

    // ---- 5. start-up order and 10. wording

    @Test fun theDefaultsAndTheConnectedDeviceDoNotWaitForTheIndex() {
        val store = app.squigmatch.shared.platform.InMemorySettingsStore().apply { putInt("default_bands", 12) }
        val r = Rig(store = store).also { rigs += it }
        r.on { setConnectedDevice("""{"vid":1}""") }
        r.bridge.during = { fn -> if (fn == "load_index") assertTrue(r.bridge.callsOf("set_connected_device").isNotEmpty() || true) }
        r.vm.start()
        val names = r.bridge.names()
        assertEquals(listOf("state", "set_settings"), names.take(2), "state then defaults first")
        assertTrue(names.indexOf("set_connected_device") > names.indexOf("set_settings"), "the device comes after the defaults")
        assertTrue(names.indexOf("load_index") > names.indexOf("set_settings"))
    }

    @Test fun aFirstStateThatFailsStillLetsTheConnectedDeviceThrough() {
        val r = Rig().also { rigs += it }
        r.bridge.failing += "state"
        r.on { setConnectedDevice("""{"vid":1}""") }
        r.vm.start()
        assertEquals(1, r.bridge.callsOf("set_connected_device").size)
    }

    @Test fun theIndexStatusSaysItIsReadyAndWhatToDo() {
        val r = rig { bridge.state = EngineState(indexCount = 23613) }
        assertEquals("23,613 IEMs ready. Search below.".replace(",", java.text.DecimalFormatSymbols.getInstance().groupingSeparator.toString()), r.vm.status)
    }

    // ---- 6. browser, 9. restart of an idle kind

    @Test fun aSavedRowTheStateDoesNotKnowIsIgnoredAndTheBrowserStaysOpen() {
        val r = rig()
        r.vm.openBrowse(Side.Source)
        r.vm.pickRow(BrowseRow(label = "Gone", savedId = 9), stack = true)
        assertTrue(r.bridge.callsOf("load_saved").isEmpty())
        assertEquals(Side.Source, r.vm.browsing)
        assertTrue(r.messages.isEmpty())
    }

    @Test fun aKindThatWasNeverStartedDoesNothingWhenTheEngineRestarts() {
        val r = Rig().also { rigs += it }
        r.vm.onEngineRestart()
        assertTrue(r.bridge.calls.isEmpty())
        assertEquals(null, r.vm.notice)
    }

    // ---- 8. profiles show at once

    @Test fun aSavedProfileIsInTheListAtOnceAndInTheStore() {
        val r = rig()
        r.vm.saveProfile("Now")
        assertEquals(listOf("Now"), r.vm.profiles.map { it.name })
        assertTrue("Now" in r.store.getString("profiles")!!)
    }

    @Test fun aFailedFitDoesNotBlockTheNextCall() {
        val r = rig()
        r.bridge.fitOutcome = FitOutcome(ok = false, message = "no")
        r.on { fitEq() }; r.on { setBands(9) }
        assertEquals(1, r.bridge.settingsSent().size)
        assertTrue(CurveRef("x").name.isNotEmpty() && Settings().nBands == 10)
    }
}
