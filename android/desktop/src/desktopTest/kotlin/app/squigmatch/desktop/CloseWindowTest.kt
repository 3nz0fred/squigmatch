package app.squigmatch.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.device.HwProbeDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.device.HwReadSlotDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.apo.ApoOutputsViewModel
import app.squigmatch.shared.apo.ApoPushViewModel
import app.squigmatch.shared.device.DeviceTransportClient
import app.squigmatch.shared.device.SharedDeviceEntry
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.platform.SettingsStore
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Closing the window, and hearing about a failed write, from any tab: through the whole window. */
class CloseWindowTest {
    private val gate = CountDownLatch(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    /** Nothing but the setting says which folder: the app's own two view models have to pass it on. */
    @Test fun pushToApoAndRemoveUseTheFolderChosenInSettings() {
        val services = inMemoryPlatformServices()
        services.settings.appSettings().update { it.copy(apoFolder = "E:/my-apo") }
        window(device(), services = services)
        waitFor { iemShown.canUseFit }
        click("Push to APO")
        waitFor { shows("Folder: E:/my-apo") }
        assertEquals(listOf<Any?>("E:/my-apo", "E:/my-apo"), apoFolders.toList())   // status, preview
        click("Push")
        gate.countDown()
        waitFor { shows("Problem updating Equalizer APO") }
        assertEquals("E:/my-apo", pushedTo)
    }

    @Test fun settingsRemovesFromTheFolderTheUserChose() {
        val services = inMemoryPlatformServices()
        services.settings.appSettings().update { it.copy(apoFolder = "E:/my-apo") }
        window(device(), services = services, settingsOpen = true)
        waitFor { shows("KA15 (not connected)") }
        click("Remove")
        assertTrue(shows("Remove the profile for KA15 (not connected)?"))
        gate.countDown()
        click("Remove profile")
        waitFor { removedFrom != null }
        assertEquals("E:/my-apo", removedFrom)
    }

    private var closed = 0
    @Volatile private var pushedTo: Any? = null
    @Volatile private var removedFrom: Any? = null
    private var keptOpen = 0
    private var closeRequested by mutableStateOf(false)
    private var scene: ImageComposeScene? = null

    @AfterEach fun cleanUp() { gate.countDown(); scene?.close(); scope.cancel() }

    @Volatile private var foreign = false
    @Volatile private var lost = false
    @Volatile private var protectedFolder = false
    @Volatile private var summary = "first fit"
    private val apoFolders = java.util.concurrent.CopyOnWriteArrayList<Any?>()
    @Volatile private var fitGate: CountDownLatch? = null
    private lateinit var iemShown: MatchViewModel
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "hw_plan" -> """{"eq":${args[0]},"exact":true}"""
            "problem_details" ->
                if (foreign) """{"code":"apo_foreign_file","data":{}}"""
                else """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":160}}"""
            "apo_desk_preview" -> { apoFolders += args[3]; """{"file":"x.txt"}""" }
            "apo_desk_status" -> {
                apoFolders += args.firstOrNull()
                """{"found":true,"config_dir":"D:/apo","assignments":[{"guid":"{a}","label":"KA15","file":"ka.txt","connected":false}]}"""
            }
            "apo_desk_remove" -> {
                removedFrom = args[2]
                if (protectedFolder && args[3] != true) """{"ok":false,"needs_admin":true,"message":"No permission, so nothing was changed."}"""
                else {
                    gate.await(10, TimeUnit.SECONDS)
                    throw Engine.EngineError("config.txt couldn't be written.")
                }
            }
            "apo_desk_push" -> {
                pushedTo = args[3]
                if (protectedFolder && args[5] != true) """{"ok":false,"needs_admin":true,"message":"No permission, so nothing was changed."}"""
                else {
                gate.await(10, TimeUnit.SECONDS)
                if (lost) throw Engine.EngineLost("The engine stopped unexpectedly.")
                throw Engine.EngineError("config.txt couldn't be written.")
                }
            }
            "eq_history_list", "presets_list" -> "[]"
            "state" -> """{"summary":"$summary","curves":{"filters":[{"type":"PK","fc":1000,"gain":1.0,"q":1.0}]}}"""
            "eq_from_fit" -> { fitGate?.await(10, TimeUnit.SECONDS); """{"preamp":-1.0,"bands":[{"type":"PK","fc":1000,"gain":1.0,"q":1.0}]}""" }
            else -> "{}"
        }
    })

    private val info = DeviceInfoDto(
        key = "k", product = "FiiO KA15", model = "KA15", supported = true, maxBands = 10,
        slots = listOf(DeviceSlotDto(160, "USER1", writable = true)),
    )
    private val entry = SharedDeviceEntry(
        name = "k", path = "k", vid = 1, pid = 2, product = "FiiO KA15", manufacturer = "FiiO", serial = "k",
        audio = true, bluetooth = false, connected = true, permitted = true, raw = "{}", info = info,
    )

    private inner class Client : DeviceTransportClient {
        var holdRead = false
        var holdWrite = false
        var holdList = false
        var holdReadAll = false
        var found = listOf(entry)
        @Volatile var restores = 0
        override fun list(readDescriptors: Boolean): List<SharedDeviceEntry> {
            if (holdList) gate.await(10, TimeUnit.SECONDS)
            return found
        }
        override fun presence() = listOf(entry)
        override fun read(device: SharedDeviceEntry): HwReadDto {
            if (holdRead) gate.await(10, TimeUnit.SECONDS)
            return HwReadDto(slot = 160, slots = info.slots)
        }
        override fun readAll(device: SharedDeviceEntry): HwReadDto {
            if (holdReadAll) gate.await(10, TimeUnit.SECONDS)
            return read(device)
        }
        override fun readSlot(device: SharedDeviceEntry, slotId: Int) = HwReadSlotDto(slot = slotId)
        override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String): HwWriteDto {
            if (holdWrite) gate.await(10, TimeUnit.SECONDS)
            throw Engine.EngineError("Writing to the device failed.")
        }
        override fun select(device: SharedDeviceEntry, slot: Int) = HwSlotDto(slot = slot)
        override fun enable(device: SharedDeviceEntry, on: Boolean) = HwEnableDto(enabled = on, slot = 160)
        override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?) = HwRestoreDto(verified = true).also { restores++ }
        override fun dac(device: SharedDeviceEntry) = JsonObject(emptyMap())
        override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String) = JsonObject(emptyMap())
        override fun probe(device: SharedDeviceEntry) = HwProbeDto()
        override fun report(device: SharedDeviceEntry, extra: String) = ""
    }

    private val client = Client()

    private fun device(overdueMs: Long = 60_000): SharedDeviceViewModel =
        SharedDeviceViewModel(engine, client, scope, Dispatchers.IO, overdueMs = overdueMs).also { vm ->
            vm.refresh()
            waitFor { vm.ui.value.read != null && !vm.ui.value.working }
        }

    private fun window(
        vm: SharedDeviceViewModel, apo: ApoPushViewModel? = null, tab: Int = 0,
        services: PlatformServices = inMemoryPlatformServices(),
        apoList: ApoOutputsViewModel? = null, settingsOpen: Boolean = false, chooseFolder: suspend (String?) -> String? = { null },
    ) {
        val settings = services.settings.appSettings()
        val iem = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
        val hp = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
        iemShown = iem
        scene = ImageComposeScene(1440, 900, Density(1f)) {
            MatchApp(
                iem, hp, engine, services, Appearance.fromProperties(), initialTab = tab, deviceViewModel = vm, apoViewModel = apo,
                apoOutputsViewModel = apoList, initialSettingsOpen = settingsOpen, chooseFolder = chooseFolder,
                closeRequested = closeRequested, onClose = { closed++ }, onKeepOpen = { keptOpen++; closeRequested = false },
            )
        }
        settle()
    }

    private var time = 0L
    private fun settle(frames: Int = 8) { repeat(frames) { scene!!.render(time); time += 50_000_000L } }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!what()) { assertTrue(System.currentTimeMillis() < end, "timed out"); Thread.sleep(10); scene?.let { settle(2) } }
    }

    private fun nodes(): List<SemanticsNode> {
        fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
        return scene!!.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
    }
    private fun shows(part: String) = nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { part in it.text } == true }
    private fun click(label: String) {
        val n = nodes().first { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true && SemanticsActions.OnClick in n.config }
        n.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    private fun SharedDeviceViewModel.write() {
        planWrite(EqDocument(0.0, listOf(EqBandDto("PK", 1000.0, 1.0, 1.0, true))), "IEM fit", 160)
        waitFor { ui.value.plan != null }
        confirmWrite()
    }

    @Test fun aFailedWriteIsShownOnEveryTab() {
        val vm = device()
        window(vm)
        vm.write()
        waitFor { vm.ui.value.outcome != null && vm.ui.value.busy == null }
        settle()
        assertTrue(shows("may be partly written"))
    }

    @Test fun closingWaitsForAWriteAndThenShowsWhyItStayed() {
        val vm = device()
        window(vm)
        client.holdWrite = true
        vm.write()
        closeRequested = true
        settle()
        assertEquals(0, closed)
        assertTrue(shows("SquigMatch will close"))
        gate.countDown()
        waitFor { keptOpen == 1 }
        settle()
        assertEquals(0, closed)
        assertTrue(shows("may be partly written"))
    }

    @Test fun aReadDoesNotHoldTheWindow() {
        val vm = device()
        window(vm)
        client.holdRead = true
        vm.read()
        closeRequested = true
        waitFor { closed == 1 }
    }

    @Test fun aWriteThatHangsOffersToCloseAnyway() {
        val vm = device(overdueMs = 1_500)   // long enough for the first frames to come before it
        window(vm)
        client.holdWrite = true
        vm.write()
        closeRequested = true
        settle()
        assertTrue(!shows("Close anyway"))
        waitFor { shows("Close anyway") }
        assertTrue(shows("partly written") && shows("backup"))
        click("Close anyway")
        assertEquals(1, closed)
        assertTrue(shows("Closing"))
    }

    private fun partlyWritten(): SharedDeviceViewModel {
        val vm = device()
        window(vm)
        vm.write()
        waitFor { vm.ui.value.outcome?.restorePath != null && !vm.ui.value.working }
        return vm
    }

    @Test fun closingJustAfterRestoreWaitsForTheRestore() {
        val vm = partlyWritten()
        client.holdList = true
        vm.restoreFromOutcome()
        closeRequested = true
        settle()
        assertEquals(0, closed)
        assertTrue(shows("Looking for the device"))
        gate.countDown()
        waitFor { closed == 1 }
        assertEquals(1, client.restores)
    }

    @Test fun closingStaysWhenTheDeviceToRestoreIsGone() {
        val vm = partlyWritten()
        client.holdList = true
        client.found = emptyList()
        vm.restoreFromOutcome()
        closeRequested = true
        settle()
        gate.countDown()
        waitFor { keptOpen == 1 }
        settle()
        assertEquals(0, closed)
        assertTrue(shows("Plug the device back in"))
    }

    @Test fun aCloseThatWaitsForAReadSaysSo() {
        val vm = device()
        window(vm)
        client.holdReadAll = true
        vm.readAll()
        closeRequested = true
        waitFor { closed == 1 }
        settle()
        assertTrue(shows("Closing"))
    }

    @Test fun aLostPushSaysTheResultIsUnknown() {
        lost = true
        val apo = ApoPushViewModel(engine, scope, Dispatchers.IO)
        window(device(), apo)
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        gate.countDown()
        waitFor { !apo.ui.value.pushing }
        settle()
        assertTrue(shows("Problem updating Equalizer APO") && !shows("wasn't updated"))
        assertTrue(shows("isn't known"))
    }

    private fun iemFitOffered() = nodes().first { n ->
        SemanticsActions.OnClick in n.config && n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "IEM fit" } == true
    }.config.getOrNull(SemanticsProperties.Disabled) == null

    @Test fun theDeviceTabNeverOffersTheFitFromBeforeUnderANewSummary() {
        window(device(), tab = 4)
        iemShown.refreshState()
        waitFor { shows("first fit") && iemFitOffered() }
        fitGate = CountDownLatch(1)
        summary = "second fit"
        iemShown.refreshState()
        waitFor { shows("second fit") }
        assertTrue(!iemFitOffered())
        fitGate!!.countDown()
        waitFor { iemFitOffered() }
    }

    @Test fun theEditorInTheWindowSavesOnTheSettingsWriter() {
        val base = inMemoryPlatformServices()
        val queued = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        var saved = 0
        val files = object : SettingsFiles {
            override val writeExecutor = java.util.concurrent.Executor { queued += it }
            override fun open(name: String): SettingsStore {
                val inner = base.settings.open(name)
                if (name != "eq_editor") return inner
                return object : SettingsStore by inner {
                    override fun putString(key: String, value: String?) { saved++; inner.putString(key, value) }
                }
            }
        }
        window(device(), tab = 3, services = PlatformServices(files, base.files, base.clipboard, base.sharer, base.urls))
        click("Add band")
        waitFor { queued.isNotEmpty() }
        assertEquals(0, saved)   // nothing is written on the window's thread
        while (queued.isNotEmpty()) queued.poll().run()
        assertTrue(saved > 0)
    }

    private fun removal(): ApoOutputsViewModel = ApoOutputsViewModel(engine, scope, Dispatchers.IO).also { list ->
        window(device(), apoList = list)
        list.load()
        waitFor { list.ui.value.assignments.isNotEmpty() }
        list.ask(list.ui.value.assignments.single())
        settle()
        assertTrue(shows("Remove the profile for KA15 (not connected)?"))
    }

    @Test fun closingWaitsForAnApoRemoval() {
        val list = removal()
        click("Remove profile")
        closeRequested = true
        settle()
        assertEquals(0, closed)
        assertTrue(shows("Removing the Equalizer APO profile"))
        gate.countDown()
        waitFor { keptOpen == 1 }
        assertEquals(0, closed)
        settle()
        assertTrue(shows("Problem updating Equalizer APO") && shows("config.txt couldn't be written."))
    }

    @Test fun closingWaitsWhileWindowsAsksForARemoval() {
        protectedFolder = true
        val list = removal()
        click("Remove profile")
        waitFor { list.ui.value.askAdmin != null }
        settle()
        click("Continue as administrator")
        closeRequested = true
        settle()
        assertEquals(0, closed)
        assertTrue(shows("Waiting for Windows permission") && shows("once Windows has had your answer"))
        gate.countDown()
        waitFor { keptOpen == 1 }
        assertEquals(0, closed)
    }

    @Test fun settingsListsProfilesAndRemovesFromTheFolderTheUserChose() {
        val services = inMemoryPlatformServices()
        var started: String? = "unasked"
        window(device(), services = services, settingsOpen = true, chooseFolder = { started = it; "E:/my-apo" })
        waitFor { shows("KA15 (not connected)") }
        assertTrue(shows("Found at D:/apo"))
        click("Choose folder…")
        waitFor { shows("Chosen folder: D:/apo") }
        assertEquals("D:/apo", started)
        assertEquals("E:/my-apo", services.settings.appSettings().settings.value.apoFolder)
        assertEquals("E:/my-apo", apoFolders.last())
        click("Remove")
        assertTrue(shows("Remove the profile for KA15 (not connected)?"))
        click("Cancel")
        click("Use the installed folder")
        waitFor { shows("Found at D:/apo") }
        assertEquals(null, apoFolders.last())
    }

    @Test fun closingWaitsForAnApoPush() {
        val apo = ApoPushViewModel(engine, scope, Dispatchers.IO)
        window(device(), apo)
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        closeRequested = true
        settle()
        assertEquals(0, closed)
        gate.countDown()
        waitFor { keptOpen == 1 }   // the push failed: stay, so the message is read
        assertEquals(0, closed)
        settle()
        assertTrue(shows("config.txt couldn't be written."))
    }

    @Test fun closingWaitsWhileWindowsAsksForPermission() {
        protectedFolder = true
        val apo = ApoPushViewModel(engine, scope, Dispatchers.IO)
        window(device(), apo)
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        waitFor { apo.ui.value.askAdmin != null }
        settle()
        assertTrue(shows("Continue as administrator"))
        click("Continue as administrator")
        closeRequested = true
        settle()
        assertEquals(0, closed)
        assertTrue(shows("Waiting for Windows permission") && shows("once Windows has had your answer"))
        gate.countDown()
        waitFor { keptOpen == 1 }
        assertEquals(0, closed)
        settle()
        assertTrue(shows("config.txt couldn't be written."))
    }

    @Test fun closingStaysForAPermissionQuestionThatOpenedMeanwhile() {
        protectedFolder = true
        val gated = CountDownLatch(1)
        val slow = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "apo_desk_preview" -> """{"file":"x.txt"}"""
                "apo_desk_push" -> { gated.await(10, TimeUnit.SECONDS); """{"ok":false,"needs_admin":true,"message":"No permission."}""" }
                else -> "{}"
            }
        })
        val apo = ApoPushViewModel(slow, scope, Dispatchers.IO)
        window(device(), apo)
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        closeRequested = true
        settle()
        gated.countDown()
        waitFor { keptOpen == 1 || closed == 1 }
        assertEquals(0, closed)
        assertNotNull(apo.ui.value.askAdmin)
    }

    @Test fun aPushFailureIsShownOnWhateverTabIsUp() {
        val apo = ApoPushViewModel(engine, scope, Dispatchers.IO)
        window(device(), apo)
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        gate.countDown()
        waitFor { !apo.ui.value.pushing }
        settle()
        assertTrue(shows("config.txt couldn't be written."))
    }

    @Test fun closingStaysForAReplaceQuestionThatOpenedMeanwhile() {
        val apo = ApoPushViewModel(engine, scope, Dispatchers.IO)
        window(device(), apo)
        foreign = true
        apo.request("x", say = {}) { EqDocument(0.0, emptyList()) }
        waitFor { apo.ui.value.preview != null }
        apo.confirm()
        closeRequested = true
        settle()
        gate.countDown()
        waitFor { keptOpen == 1 || closed == 1 }
        assertEquals(0, closed)
        assertTrue(apo.ui.value.askReplace)
    }
}
