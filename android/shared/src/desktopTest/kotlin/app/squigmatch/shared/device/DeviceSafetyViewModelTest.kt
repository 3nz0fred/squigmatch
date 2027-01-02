package app.squigmatch.shared.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Writing, restoring and undoing against a fake device: what is sent, and what the user is told. */
class DeviceSafetyViewModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val threaded = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach fun cleanUp() { scope.cancel(); threaded.cancel() }

    private fun entry(id: String, title: String): SharedDeviceEntry {
        val slots = listOf(DeviceSlotDto(160, "USER1", writable = true), DeviceSlotDto(161, "USER2", writable = true))
        return SharedDeviceEntry(
            name = id, path = id, vid = 1, pid = 2, product = title, manufacturer = "FiiO", serial = id,
            audio = true, bluetooth = false, connected = true, permitted = true, raw = """{"key":"$id"}""",
            info = DeviceInfoDto(key = id, product = title, model = title, supported = true, maxBands = 10, slots = slots),
        )
    }

    private val ka15 = entry("usb://ka15", "FiiO KA15")
    private val btr = entry("usb://btr", "FiiO BTR17")
    private val eq = EqDocument(-1.0, listOf(EqBandDto("PK", 2000.0, 1.5, 1.0, true)))

    private var problem = "null"
    private var planGate: java.util.concurrent.CountDownLatch? = null
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "hw_plan" -> { planGate?.await(); """{"eq":${args[0]},"exact":true}""" }
            "hw_known", "hw_dac_labels", "hw_names", "hw_catalogue_status" -> "{}"
            "eq_history_list", "presets_list" -> "[]"
            "problem_details" -> problem
            "hw_backups" -> """{"freqs":[],"backups":[
                {"path":"b/new.json","slot":161,"slot_name":"USER2","saved":"2026-12-22T14:02:00","kind":"write","bands":2,"summary":"2 bands, preamp -3 dB"},
                {"path":"b/old.json","slot":160,"slot_name":"USER1","saved":"2026-12-01T09:00:00","kind":"restore","bands":1,"summary":"1 band, preamp 0 dB"}]}"""
            else -> "{}"
        }
    })

    private inner class Fake(val devices: List<SharedDeviceEntry> = listOf(ka15, btr)) : DeviceTransportClient {
        var writes = 0
        var lists = 0
        val restores = mutableListOf<Pair<String?, String>>()   // backup path, device
        val thenSlots = mutableListOf<Int?>()
        val paths = mutableListOf<String>()   // the device path each restore went to
        var warnings = emptyList<String>()
        var present: List<SharedDeviceEntry>? = null
        var onRead: () -> Unit = {}
        var onWrite: () -> Unit = {}
        var onRestore: () -> Unit = {}
        var restoreVerified = true
        var stateAvailable = true
        var dac = JsonObject(mapOf("filter" to JsonPrimitive(1)))
        var dacAfterSet: JsonObject? = null
        var listFails: String? = null
        override fun list(readDescriptors: Boolean): List<SharedDeviceEntry> {
            lists++
            listFails?.let { throw Engine.EngineError(it) }
            return present ?: devices
        }
        override fun presence() = devices
        /** What the device reports about its slots once read (null: what the scan said). */
        var readSlots: List<DeviceSlotDto>? = null
        var offId: Int? = null
        var playing = 160
        override fun read(device: SharedDeviceEntry): HwReadDto {
            onRead()
            return HwReadDto(slot = playing, dac = dac, slots = readSlots ?: device.info.slots, disabledSlot = offId ?: device.info.disabledSlot)
        }
        override fun readAll(device: SharedDeviceEntry) = read(device)
        override fun readSlot(device: SharedDeviceEntry, slotId: Int) = HwReadSlotDto(slot = slotId)
        override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String): HwWriteDto {
            onWrite()
            writes++
            return HwWriteDto(
                backup = "b/write$writes.json", verified = true, slot = slot, slots = device.info.slots,
                stateAvailable = stateAvailable, dac = if (stateAvailable) dac else JsonObject(emptyMap()),
            )
        }
        override fun select(device: SharedDeviceEntry, slot: Int): HwSlotDto {
            if ((readSlots ?: device.info.slots).none { it.id == slot }) throw Engine.EngineError("${device.title} has no slot $slot.")
            playing = slot
            return HwSlotDto(slot = slot, slots = device.info.slots, disabledSlot = device.info.disabledSlot)
        }
        override fun enable(device: SharedDeviceEntry, on: Boolean): HwEnableDto {
            playing = if (on) 160 else (device.info.disabledSlot ?: 160)
            return HwEnableDto(enabled = on, slot = playing, slots = device.info.slots, disabledSlot = device.info.disabledSlot)
        }
        override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?): HwRestoreDto {
            restores += backupPath to device.name
            thenSlots += thenSlot
            paths += device.path
            onRestore()
            return HwRestoreDto(
                restored = backupPath.orEmpty(), slot = 160, active = 160, verified = restoreVerified,
                replacedBackup = "b/replaced.json", warnings = warnings,
            )
        }
        override fun dac(device: SharedDeviceEntry) = dac
        override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String) = dacAfterSet ?: dac
        override fun probe(device: SharedDeviceEntry) = HwProbeDto()
        override fun report(device: SharedDeviceEntry, extra: String) = ""
    }

    private fun vm(fake: Fake, sc: CoroutineScope = scope, io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined, overdueMs: Long = 60_000) =
        SharedDeviceViewModel(engine, fake, sc, io, overdueMs = overdueMs).also {
            it.refresh()
            waitFor { it.ui.value.let { u -> u.selected != null && !u.working } }
        }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!what()) { assertTrue(System.currentTimeMillis() < end, "timed out"); Thread.sleep(5) }
    }

    private fun SharedDeviceViewModel.write() { planWrite(eq, "IEM fit", 160); confirmWrite() }

    // ---------------------------------------------------------------- undo (I1)

    @Test fun samePathWithDifferentIdentityRequiresAnotherPreview() {
        val fake = Fake(listOf(ka15))
        val vm = vm(fake)
        vm.planWrite(eq, "IEM fit", 160)
        assertNotNull(vm.ui.value.plan)
        fake.present = listOf(ka15.copy(info = ka15.info.copy(key = "replacement")))
        vm.refresh(reread = true)
        vm.confirmWrite()
        assertEquals(0, fake.writes)
        assertNull(vm.ui.value.plan)
        assertTrue(vm.ui.value.errorBanner.orEmpty().contains("preview again"))
    }

    @Test fun eachUndoRestoresItsOwnBackup() {
        val fake = Fake()
        val vm = vm(fake)
        vm.write(); vm.write()
        vm.undoLast(); vm.undoLast()
        assertEquals(listOf("b/write2.json", "b/write1.json"), fake.restores.map { it.first })
        assertNull(vm.ui.value.undoTop)
    }

    @Test fun aFailedUndoKeepsTheEntry() {
        val fake = Fake()
        val vm = vm(fake)
        vm.write()
        fake.onRestore = { throw Engine.EngineError("Writing to the device failed.") }
        problem = """{"code":"restore_incomplete","data":{"backup":"b/x.json","restoring":"b/write1.json","slot":160}}"""
        vm.undoLast()
        assertNotNull(vm.ui.value.undoTop)
        assertEquals("b/write1.json", vm.ui.value.outcome?.restorePath)
        fake.onRestore = {}
        vm.undoLast()
        assertNull(vm.ui.value.undoTop)
        assertEquals(listOf("b/write1.json", "b/write1.json"), fake.restores.map { it.first })
    }

    @Test fun anUndoThatReadsBackDifferentlyKeepsTheEntry() {
        val fake = Fake().apply { restoreVerified = false }
        val vm = vm(fake)
        vm.write(); vm.undoLast()
        assertNotNull(vm.ui.value.undoTop)
    }

    // ---------------------------------------------------------------- hand-off (I2)

    @Test fun aHandedOverEqIsItsOwnSelectedRow() {
        val vm = vm(Fake())
        vm.setQuickLoadTab(QuickLoadTab.Presets)
        vm.receiveFromMatch(eq, "IEM fit", toConnected = false)
        val ui = vm.ui.value
        assertEquals(QuickLoadTab.Current, ui.quickLoadTab)
        assertEquals("IEM fit", ui.handed?.title)
        assertEquals(eq, ui.handed?.eq)
        assertEquals(ui.handed?.id, ui.selectedQuickId)
        vm.selectDevice(btr.name)
        assertEquals(eq, chosenSource(listOf(vm.ui.value.handed!!), vm.ui.value.selectedQuickId)?.eq)
    }

    @Test fun aMissingSelectionIsNeverReplacedByAnotherEq() {
        val editor = QuickLoadSource("editor", "EQ editor", "", eq)
        assertNull(chosenSource(listOf(editor), "iem"))
        assertNull(chosenSource(listOf(editor), null))
        assertNull(chosenSource(listOf(editor.copy(enabled = false)), "editor"))
        assertEquals(editor, chosenSource(listOf(editor), "editor"))
    }

    // ---------------------------------------------------------------- outcomes and busy (I3, I4, I5)

    @Test fun theBusyLineNamesTheDevice() {
        val fake = Fake()
        val vm = vm(fake)
        var seen: String? = null
        fake.onWrite = { seen = vm.ui.value.busy }
        vm.write()
        assertEquals("Writing to the FiiO KA15…", seen)
        assertNull(vm.ui.value.busy)
    }

    @Test fun theOutcomeAppearsEvenIfTheSelectionChanged() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { vm.setStateForTest(vm.ui.value.copy(selected = btr.name)) }
        vm.write()
        val ui = vm.ui.value
        assertTrue(ui.outcome!!.title.contains("FiiO KA15"), ui.outcome!!.title)
        assertNotNull(ui.undo.top(ka15.info.key))
    }

    @Test fun theDeviceCannotBeChangedWhileBusy() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { vm.selectDevice(btr.name); vm.setShowAll(true) }
        vm.write()
        assertEquals(ka15.name, vm.ui.value.selected)
    }

    @Test fun aPartWrittenSlotSaysSoAndOffersRestore() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Writing to the device failed.") }
        problem = """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":160}}"""
        vm.write()
        val o = vm.ui.value.outcome!!
        assertTrue(o.title.contains("may be partly written") && o.title.contains("FiiO KA15"), o.title)
        assertTrue(o.detail.contains("before.json"), o.detail)
        assertEquals("b/before.json", o.restorePath)
        assertNotNull(vm.ui.value.undoTop)
        vm.selectDevice(btr.name)
        vm.restoreFromOutcome()
        assertEquals(listOf<Pair<String?, String>>("b/before.json" to ka15.name), fake.restores)
        assertNull(vm.ui.value.undo.top(ka15.info.key))
    }

    @Test fun anyFailedWriteShowsAnOutcomeNamingTheDevice() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("The slot couldn't be selected. Nothing was written.") }
        vm.write()
        val o = vm.ui.value.outcome!!
        assertTrue(o.title.contains("FiiO KA15"), o.title)
        assertTrue(o.detail.contains("Nothing was written"), o.detail)
        assertNull(o.restorePath)
    }

    @Test fun aWriteWithNoAnswerSaysTheResultIsUnknown() {
        for (failure in listOf(Engine.EngineLost("The engine stopped unexpectedly.\ntrace"), RuntimeException("garbled reply"))) {
            val fake = Fake()
            val vm = vm(fake)
            fake.onWrite = { throw failure }
            vm.write()
            val o = vm.ui.value.outcome!!
            assertTrue(o.title.contains("unknown") && o.title.contains("FiiO KA15"), o.title)
            assertTrue(o.detail.contains("read the slot again") && !o.detail.contains("trace"), o.detail)
        }
    }

    @Test fun aRefusalBeforeWritingKeepsItsOwnMessage() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Slot 9 can't be written.") }
        vm.write()
        val o = vm.ui.value.outcome!!
        assertEquals("Writing to the FiiO KA15 failed", o.title)
        assertEquals("Slot 9 can't be written.", o.detail)
    }

    @Test fun aRestoreWithNoAnswerSaysTheResultIsUnknown() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onRestore = { throw Engine.EngineLost("The engine stopped unexpectedly.") }
        vm.askRestore()
        waitFor { vm.ui.value.ask != null }
        vm.confirmAsk()
        val o = vm.ui.value.outcome!!
        assertTrue(o.title.contains("unknown") && o.title.contains("FiiO KA15"), o.title)
    }

    @Test fun undoingEqWasOffTurnsItOffAndLeavesTheOlderUndoReachable() {
        val off = ka15.copy(info = ka15.info.copy(disabledSlot = 240, canDisable = true))
        val fake = Fake(listOf(off))
        val vm = vm(fake)
        vm.write()
        vm.setEnabled(false)
        vm.setEnabled(true)
        vm.undoLast()
        assertEquals(240, vm.ui.value.activeSlot, vm.ui.value.errorBanner)
        vm.undoLast()   // turn it back on
        vm.undoLast()   // the write
        assertEquals(listOf<Pair<String?, String>>("b/write1.json" to off.name), fake.restores)
        assertNull(vm.ui.value.undoTop)
    }

    @Test fun noUndoIsOfferedForAPresetThatCannotBeSelectedAgain() {
        val fake = Fake()
        fake.playing = 2                        // a preset of its own, not one of the slots it lists
        val vm = vm(fake)
        vm.selectSlot(160)
        assertEquals(160, vm.ui.value.activeSlot, vm.ui.value.errorBanner)
        assertNull(vm.ui.value.undoTop)
        val other = ka15.info.slots.first { it.id != 160 }.id
        vm.selectSlot(other)
        assertTrue(vm.ui.value.undoTop != null)
    }

    @Test fun slotIdsFromTheReadReplaceTheOnesFromTheScan() {
        val stale = ka15.copy(info = ka15.info.copy(disabledSlot = 10, slots = listOf(DeviceSlotDto(7, "USER1", writable = true), DeviceSlotDto(9, "USER3", writable = true))))
        val fake = Fake(listOf(stale))
        fake.readSlots = listOf(DeviceSlotDto(160, "USER1", writable = true), DeviceSlotDto(162, "USER3", writable = true))
        fake.offId = 240
        fake.playing = 240
        val vm = vm(fake)
        val ui = vm.ui.value
        assertEquals(false, ui.eqEnabled())
        vm.showSlot(162)
        vm.planWrite(eq, "IEM fit")
        assertEquals(162, vm.ui.value.plan?.slot)
        assertEquals("USER3", vm.ui.value.plan?.slotName)
    }

    @Test fun aRestoreThatFailsAgainKeepsItsButton() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Writing to the device failed.") }
        problem = """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":160}}"""
        vm.write()
        problem = "null"
        fake.onRestore = { throw Engine.EngineError("The device didn't answer.") }
        vm.restoreFromOutcome()
        assertEquals("b/before.json", vm.ui.value.outcome?.restorePath)
    }

    @Test fun aSearchThatFailsIsNotAMissingDevice() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Writing to the device failed.") }
        problem = """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":160}}"""
        vm.write()
        val told = vm.ui.value.outcome!!.detail
        fake.listFails = "The engine stopped."
        vm.restoreFromOutcome()
        var o = vm.ui.value.outcome!!
        assertTrue("The engine stopped." in o.detail && "Plug" !in o.detail, o.detail)
        assertEquals("b/before.json", o.restorePath)
        fake.listFails = null
        fake.present = emptyList()
        vm.restoreFromOutcome()
        o = vm.ui.value.outcome!!   // the newer note replaces the older
        assertTrue(o.detail.startsWith("Plug") && "The engine stopped." !in o.detail && o.detail.endsWith(told), o.detail)
        assertTrue(fake.restores.isEmpty())
    }

    @Test fun aReplacedPreviewSaysNothing() {
        val fake = Fake()
        val vm = vm(fake, io = Dispatchers.IO)
        val gate = java.util.concurrent.CountDownLatch(1)
        planGate = gate
        vm.planWrite(eq, "first", 160)
        Thread.sleep(100)
        vm.planWrite(eq, "second", 160)
        Thread.sleep(100)
        gate.countDown()
        waitFor { vm.ui.value.plan != null }
        Thread.sleep(100)
        assertEquals("second", vm.ui.value.plan?.label)
        assertNull(vm.ui.value.errorBanner)
    }

    @Test fun aSlowWriteReadsAsStillWorkingAndStaysLocked() {
        val fake = Fake()
        val vm = vm(fake, threaded, Dispatchers.IO, overdueMs = 50)
        val release = CountDownLatch(1)
        fake.onWrite = { release.await(5, TimeUnit.SECONDS) }
        vm.planWrite(eq, "IEM fit", 160)
        waitFor { vm.ui.value.plan != null }
        vm.confirmWrite()
        waitFor { vm.ui.value.busy?.startsWith("Still writing to the FiiO KA15") == true }
        assertTrue(vm.ui.value.busy!!.contains("result is unknown"))
        assertNull(vm.ui.value.outcome)
        vm.selectDevice(btr.name)
        assertEquals(ka15.name, vm.ui.value.selected)
        release.countDown()
        waitFor { vm.ui.value.busy == null }
        assertTrue(vm.ui.value.outcome!!.verified)
    }

    @Test fun noDescriptorScanDuringAWrite() {
        val fake = Fake()
        val vm = vm(fake)
        val before = fake.lists
        var during = -1
        fake.onWrite = { vm.refresh(); during = fake.lists }
        vm.write()
        assertEquals(before, during)
        waitFor { fake.lists == before + 1 }
    }

    @Test fun dacSettingsAreKeptWhenTheDeviceCouldNotBeReadAgain() {
        val fake = Fake()
        val vm = vm(fake)
        fake.stateAvailable = false
        vm.write()
        assertEquals(fake.dac, vm.ui.value.dac)
    }

    @Test fun aDacSettingThatDidNotTakeIsNotReportedAsUpdated() {
        val fake = Fake()
        val vm = vm(fake)
        vm.setDacSetting("filter", "2")
        assertTrue(vm.ui.value.errorBanner!!.contains("FiiO KA15"), vm.ui.value.errorBanner)
        assertNull(vm.ui.value.undoTop)
        fake.dacAfterSet = JsonObject(mapOf("filter" to JsonPrimitive(2)))
        vm.setDacSetting("filter", "2")
        assertEquals("Updated filter.", vm.ui.value.message)
        assertNotNull(vm.ui.value.undoTop)
    }

    // ---------------------------------------------------------------- restore (I6)

    @Test fun restoreListsTheBackupsAndRestoresTheChosenOne() {
        val fake = Fake()
        val vm = vm(fake)
        vm.askRestore()
        val ask = vm.ui.value.ask as SharedDeviceAsk.Restore
        assertEquals("FiiO KA15", ask.deviceName)
        assertEquals(listOf("b/new.json", "b/old.json"), ask.backups.map { it.path })
        assertEquals("b/new.json", ask.selected)
        vm.selectBackup("b/old.json")
        vm.confirmAsk()
        assertEquals("b/old.json", fake.restores.single().first)
        assertTrue(vm.ui.value.outcome!!.title.contains("FiiO KA15"))
        vm.undoLast()   // the restore itself can be undone
        assertEquals("b/replaced.json", fake.restores.last().first)
    }

    // ---------------------------------------------------------------- stopped part way

    private fun partRestore(slot: Int = 160) = """{"code":"restore_incomplete","data":{"backup":"b/Y.json","restoring":"b/old.json","slot":$slot}}"""
    private val partWrite = """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":161}}"""

    private fun SharedDeviceViewModel.restoreOld() {
        askRestore()
        waitFor { ui.value.ask != null }
        selectBackup("b/old.json")
        confirmAsk()
    }

    @Test fun aRestoreThatStopsPartWayKeepsWhatItReplacedInUndo() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onRestore = { throw Engine.EngineError("The device stopped answering. Slot 160 may be partly written. The EQ it held before is saved in b/Y.json.") }
        problem = partRestore()
        vm.restoreOld()
        val o = vm.ui.value.outcome!!
        assertEquals("b/old.json", o.restorePath)
        assertEquals("Try the restore again", o.restoreLabel)
        assertTrue("old.json" in o.detail && "Slot 160" !in o.detail && "b/Y.json" !in o.detail, o.detail)
        assertEquals(UndoAction.RestoreBackup(160, "b/Y.json"), vm.ui.value.undoTop?.action)
        vm.restoreFromOutcome()   // the retry fails too: what it replaced is only the half
        assertEquals(1, vm.ui.value.undo.entries.size)
        fake.onRestore = {}
        vm.restoreFromOutcome()
        assertEquals(listOf<UndoAction>(UndoAction.RestoreBackup(160, "b/Y.json")), vm.ui.value.undo.entries.map { it.action })
    }

    @Test fun aRestoreOfAHalfWrittenSlotThatStopsAddsNoUndo() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Writing to the device failed.") }
        problem = """{"code":"write_incomplete","data":{"backup":"b/before.json","slot":160}}"""
        vm.write()
        vm.dismissOutcome()
        fake.onRestore = { throw Engine.EngineError("Writing to the device failed.") }
        problem = partRestore()
        vm.restoreOld()
        assertEquals(listOf<UndoAction>(UndoAction.RestoreBackup(160, "b/before.json")), vm.ui.value.undo.entries.map { it.action })
    }

    @Test fun aPartWrittenSlotIsNotShownAsItWasAndRestoreGoesBackToThePlayingSlot() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("The device stopped answering. Slot 161 may be partly written. The EQ it held before is saved in b/before.json.") }
        problem = partWrite
        vm.planWrite(eq, "IEM fit", 161)
        vm.confirmWrite()
        assertNull(vm.ui.value.activeSlot)
        assertNull(vm.ui.value.eqOf(161))
        val o = vm.ui.value.outcome!!
        assertTrue("USER2" in o.detail && "before.json" in o.detail && "b/before.json" !in o.detail && "Slot 161" !in o.detail, o.detail)
        vm.restoreFromOutcome()
        assertEquals(listOf<Int?>(160), fake.thenSlots)
    }

    @Test fun theDialogsRestoreLooksForTheDeviceAgain() {
        val fake = Fake()
        val vm = vm(fake)
        fake.onWrite = { throw Engine.EngineError("Writing to the device failed.") }
        problem = partWrite
        vm.write()
        fake.present = listOf(btr)   // unplugged: nothing is written, and the button stays
        vm.restoreFromOutcome()
        assertTrue(fake.restores.isEmpty())
        assertEquals("b/before.json", vm.ui.value.outcome?.restorePath)
        fake.present = listOf(ka15.copy(path = "usb://other-port"), btr)
        vm.restoreFromOutcome()
        assertEquals(listOf("usb://other-port"), fake.paths)
    }

    @Test fun aDacSettingTookOnlyWhenTheDeviceReportsIt() {
        val dac = JsonObject(mapOf("filter" to JsonPrimitive(2)))
        assertTrue(dacTook(dac, "filter", "2"))
        assertTrue(dacTook(dac, "filter", "2.0"))
        assertTrue(!dacTook(dac, "filter", "3") && !dacTook(dac, "gain", "2"))
    }

    @Test fun anUndoThatCouldNotSelectThePreviousSlotKeepsTheEntry() {
        val fake = Fake()
        val vm = vm(fake)
        vm.write()
        fake.warnings = listOf("The backup was restored, but the previous slot couldn't be selected again.")
        vm.undoLast()
        assertNotNull(vm.ui.value.undoTop)
    }

    @Test fun aChangeQueuedBehindAnOverdueReadIsOverdueToo() {
        val fake = Fake()
        val vm = vm(fake, threaded, Dispatchers.IO, overdueMs = 100)
        val release = CountDownLatch(1)
        vm.planWrite(eq, "IEM fit", 160)
        waitFor { vm.ui.value.plan != null }
        fake.onRead = { release.await(5, TimeUnit.SECONDS) }
        vm.read()
        waitFor { vm.ui.value.busy?.startsWith("Still waiting") == true }
        vm.confirmWrite()
        waitFor { vm.ui.value.change != null }
        assertTrue(vm.ui.value.change!!.overdue)
        assertTrue(vm.ui.value.change!!.line.contains("Nothing has been written"), vm.ui.value.change!!.line)
        release.countDown()
        waitFor { vm.ui.value.busy == null }
        assertEquals(1, fake.writes)
    }
}
