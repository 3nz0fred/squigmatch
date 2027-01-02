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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.CoroutineContext

class SharedDeviceViewModelTest {

    private fun ka15Entry(): SharedDeviceEntry {
        val slots = listOf(
            DeviceSlotDto(0, "Jazz", writable = false),
            DeviceSlotDto(160, "USER1", writable = true),
            DeviceSlotDto(161, "USER2", writable = true),
        )
        return SharedDeviceEntry(
            name = "usb://ka15",
            path = "usb://ka15",
            vid = 0x2972,
            pid = 0x0104,
            product = "FiiO KA15",
            manufacturer = "FiiO",
            serial = "SN1",
            audio = true,
            bluetooth = false,
            connected = true,
            permitted = true,
            raw = """{"key":"usb:2972:0104:SN1","vid":10610,"pid":260}""",
            info = DeviceInfoDto(
                key = "usb:2972:0104:SN1",
                vid = 0x2972,
                pid = 0x0104,
                product = "FiiO KA15",
                model = "FiiO KA15",
                supported = true,
                maxBands = 10,
                types = listOf("PK", "LSC", "HSC"),
                slots = slots,
                pregainMin = -12.0,
                pregainMax = 12.0,
                disabledSlot = 240,
                canDisable = true,
            ),
        )
    }

    private fun fakeEngine(): Engine = Engine(fakeBridge())

    private fun fakeBridge(): EngineBridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "hw_known" -> """{"freqs":[20,100,1000,10000,20000],"slots":[],"missing":[]}"""
            "hw_names" -> """{"160":"Daily IEM"}"""
            "hw_rename" -> """{"160":"${args[2]}"}"""
            "hw_dac_labels" -> """{}"""
            "hw_plan" -> """{"eq":${args[0]},"warnings":[],"method":"direct","reasons":[],"rms_db":0.0,"max_db":0.0,"max_at_hz":1000.0,"exact":true,"freqs":[20,1000,20000],"original_db":[0,2,0],"device_db":[0,2,0]}"""
            "eq_history_list" -> "[]"
            "presets_list" -> "[]"
            "hw_catalogue_status" -> """{"version":1,"source":"built-in","devices":10}"""
            "hw_report" -> "REPORT OK"
            else -> "{}"
        }
    }

    private fun fakeClient(devices: List<SharedDeviceEntry>): DeviceTransportClient = object : DeviceTransportClient {
        override fun list(readDescriptors: Boolean) = devices
        override fun presence() = devices
        override fun read(device: SharedDeviceEntry) = HwReadDto(
            slot = 160,
            eq = EqDocument(-2.0, listOf(EqBandDto("PK", 1000.0, 2.0, 1.4, true))),
            pregain = -2.0,
            freqs = listOf(20.0, 100.0, 1000.0, 10000.0, 20000.0),
            curveDb = listOf(0.0, 0.5, 2.0, 0.2, 0.0),
            slots = device.info.slots,
            disabledSlot = 240,
        )
        override fun readAll(device: SharedDeviceEntry) = read(device).copy(read = 3)
        override fun readSlot(device: SharedDeviceEntry, slotId: Int) = HwReadSlotDto(slot = slotId, slotId = slotId, read = 1)
        override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String) = HwWriteDto(
            backup = "backup.json", verified = true, slot = slot,
            eq = EqDocument(-2.0, listOf(EqBandDto("PK", 1000.0, 2.0, 1.4, true))),
            pregain = -2.0, freqs = listOf(20.0, 1000.0, 20000.0), curveDb = listOf(0.0, 2.0, 0.0),
            slots = device.info.slots,
        )
        override fun select(device: SharedDeviceEntry, slot: Int) = HwSlotDto(slot = slot, slots = device.info.slots)
        override fun enable(device: SharedDeviceEntry, on: Boolean) = HwEnableDto(enabled = on, slot = if (on) 160 else 240, slots = device.info.slots)
        override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?) = HwRestoreDto(restored = "backup.json", slot = 160, active = thenSlot ?: 160, verified = true, slots = device.info.slots)
        override fun dac(device: SharedDeviceEntry) = JsonObject(emptyMap())
        override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String) = JsonObject(emptyMap())
        override fun probe(device: SharedDeviceEntry) = HwProbeDto(text = "DUMP OK")
        override fun report(device: SharedDeviceEntry, extra: String) = "REPORT OK"
    }

    @Test
    fun restoredVisibilityNeverSelectsOrReadsExtraEntries() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val extra = ka15Entry().copy(audio = false)
            val saved = mutableListOf<Boolean>()
            val vm = SharedDeviceViewModel(fakeEngine(), fakeClient(listOf(extra)), scope, Dispatchers.Unconfined,
                initialState = SharedDeviceUi(showAll = true), onShowAllChanged = { saved += it })
            vm.refresh()
            assertEquals(listOf(extra), vm.ui.value.visible)
            assertNull(vm.ui.value.selected)
            assertNull(vm.ui.value.read)
            assertTrue(saved.isEmpty())
            vm.selectDevice(extra.name)
            assertNotNull(vm.ui.value.read)
            vm.setShowAll(false)
            assertTrue(vm.ui.value.visible.isEmpty())
            assertNull(vm.ui.value.selected)
            assertNull(vm.ui.value.read)
            assertNull(vm.ui.value.activeSlot)
            assertTrue(vm.ui.value.names.isEmpty())
            vm.setShowAll(true)
            assertNull(vm.ui.value.selected)
            assertEquals(listOf(false, true), saved)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshPicksSupportedDeviceAndAutoReads() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val ka15 = ka15Entry()
            val vm = SharedDeviceViewModel(fakeEngine(), fakeClient(listOf(ka15)), scope, Dispatchers.Unconfined)
            vm.refresh()
            val ui = vm.ui.value
            assertEquals("usb://ka15", ui.selected)
            assertEquals(160, ui.activeSlot)
            assertEquals("Daily IEM", ui.slotName(160))
            assertNotNull(ui.offer)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nameRulesAndExplicitPreviewChoice() {
        val rule = SlotNaming(5, "word", "letters", "BASS")
        assertTrue(rule.accepts(""))
        assertTrue(rule.accepts("A_12"))
        assertFalse(rule.accepts("A 12"))
        assertFalse(rule.accepts("abcdef"))
        assertTrue(rule.copy(kind = "ascii").accepts("A 12"))
        assertFalse(rule.copy(kind = "ascii").accepts("A  12"))
        assertFalse(rule.copy(kind = "utf8").accepts("ééé"))
        assertTrue(rule.copy(kind = "utf8").accepts("éé1"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client = fakeClient(listOf(ka15Entry()))
            val sent = mutableListOf<String>()
            val recording = object : DeviceTransportClient by client {
                override fun writeNamed(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String, name: String, kind: String): HwWriteDto {
                    sent += "$slot/$kind/$name"
                    return client.write(device, eqJson, slot, label).copy(nameResult = "Named on the device: $name")
                }
            }
            val engine = Engine(object : EngineBridge {
                override fun call(fn: String, args: List<Any?>) = if (fn == "hw_plan") {
                    assertEquals("Bass", args[2])
                    """{"eq":${args[0]},"naming":{"limit":5,"kind":"word","advice":"letters","suggestion":"BASS"}}"""
                } else fakeBridge().call(fn, args)
            })
            val vm = SharedDeviceViewModel(engine, recording, scope, Dispatchers.Unconfined)
            vm.refresh()
            vm.planWrite(EqDocument(), "Bass", 160)
            vm.confirmWrite("bad name")
            assertTrue(sent.isEmpty())
            assertEquals(rule, vm.ui.value.plan!!.plan.naming)
            vm.confirmWrite("BASS")
            assertEquals(listOf("160/word/BASS"), sent)
            assertTrue(vm.ui.value.outcome!!.detail.contains("Named on the device: BASS"))
        } finally { scope.cancel() }
    }

    @Test
    fun editingPreviewClearsWriteIntentAndNeedsAnotherPlan() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client = fakeClient(listOf(ka15Entry()))
            var writes = 0
            val recording = object : DeviceTransportClient by client {
                override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String): HwWriteDto {
                    writes++
                    return client.write(device, eqJson, slot, label)
                }
            }
            val vm = SharedDeviceViewModel(fakeEngine(), recording, scope, Dispatchers.Unconfined)
            vm.refresh()
            val eq = EqDocument(-1.0, listOf(EqBandDto("PK", 2000.0, 1.5, 1.0, true)))
            vm.receiveFromMatch(eq, "IEM fit", toConnected = true)
            val preview = vm.ui.value.plan!!
            var edits = 0
            vm.editPlan(preview) { doc, _ -> assertEquals(preview.plan.eq, doc); edits++ }
            vm.editPlan(preview) { _, _ -> edits++ }
            assertEquals(1, edits)
            vm.confirmWrite()
            assertNull(vm.ui.value.autoWriteKey)
            assertNull(vm.ui.value.plan)
            assertNull(vm.ui.value.outcome)
            assertNull(vm.ui.value.undoTop)
            assertEquals(0, writes)
            vm.receiveFromMatch(eq, "New preview", toConnected = true)
            assertNotNull(vm.ui.value.plan)
            assertEquals(0, writes)
            vm.confirmWrite()
            assertEquals(1, writes)
        } finally { scope.cancel() }
    }

    @Test
    fun receiveFromMatchSetsAutoWriteKeyAndOpensPlan() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val ka15 = ka15Entry()
            val vm = SharedDeviceViewModel(fakeEngine(), fakeClient(listOf(ka15)), scope, Dispatchers.Unconfined)
            vm.refresh()

            val eq = EqDocument(-1.0, listOf(EqBandDto("PK", 2000.0, 1.5, 1.0, true)))
            vm.receiveFromMatch(eq, "IEM fit", toConnected = true)
            assertEquals(ka15.info.key, vm.ui.value.autoWriteKey)
            assertNotNull(vm.ui.value.plan)

            vm.confirmWrite()
            assertNull(vm.ui.value.autoWriteKey)
            assertNull(vm.ui.value.plan)
            assertTrue(vm.ui.value.outcome?.verified == true)
            assertNotNull(vm.ui.value.undoTop)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun renameSlotAndCopyReportWork() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val ka15 = ka15Entry()
            val vm = SharedDeviceViewModel(fakeEngine(), fakeClient(listOf(ka15)), scope, Dispatchers.Unconfined)
            vm.refresh()

            vm.renameSlot(160, "Travel")
            assertEquals("Travel", vm.ui.value.names[160])

            vm.copyReport()
            assertEquals("REPORT OK", vm.ui.value.clipboardOut)
            assertFalse(vm.ui.value.working)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun logicHelpersMatchDesktopFormatting() {
        assertEquals("01", slotNumber(listOf(DeviceSlotDto(0, "Jazz", false), DeviceSlotDto(160, "USER1", true)), 160))
        assertEquals("10 bands \u00b7 \u22123.0 dB", bandsSummary(10, -3.0))
        assertEquals("Ready to write", planHeading(true, "KA15"))
        assertEquals("Fitted to the KA15's limits", planHeading(false, "KA15"))
    }

    /** A pasted Wavelet curve takes a few seconds to fit. */
    private fun slowPaste(test: (SharedDeviceViewModel, answer: () -> Unit) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val waiting = mutableListOf<Runnable>()
        var hold = false
        val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { if (hold) waiting += block else block.run() }
        }
        val base = fakeBridge()
        val engine = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "eq_from_text" -> if (args[0] == "GraphicEQ: bad") """{"warnings":["Wavelet curve not read: too short."]}""" else
                    """{"preamp":-3,"bands":[{"type":"PK","fc":1000,"gain":3,"q":1,"enabled":true}],"warnings":["Wavelet fit within 0.3 dB: 1 band (20 Hz to 16 kHz)."]}"""
                else -> base.call(fn, args)
            }
        })
        try {
            val vm = SharedDeviceViewModel(engine, fakeClient(listOf(ka15Entry())), scope, io)
            vm.refresh()
            hold = true
            test(vm) { hold = false; while (waiting.isNotEmpty()) waiting.removeAt(0).run() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aPasteSaysItIsReadingAndHowCloseItCameAlsoInThePreview() = slowPaste { vm, answer ->
        vm.pasteEq("GraphicEQ: 20 0; 1000 3")
        assertNotNull(vm.ui.value.reading)
        answer()
        assertNull(vm.ui.value.reading)
        assertTrue(vm.ui.value.message!!.startsWith("Wavelet fit within 0.3 dB"), vm.ui.value.message)
        vm.planWrite(vm.ui.value.handed!!.eq!!, "Pasted EQ")
        assertTrue(vm.ui.value.plan!!.note!!.startsWith("Wavelet fit within 0.3 dB"))
    }

    @Test
    fun aLatePasteNeverReplacesANewerChoice() {
        slowPaste { vm, answer ->
            vm.pasteEq("GraphicEQ: 20 0; 1000 3")
            vm.selectQuickLoad("preset:1")
            assertNull(vm.ui.value.reading)
            answer()
            assertEquals("preset:1", vm.ui.value.selectedQuickId)
            assertNull(vm.ui.value.handed)
        }
        slowPaste { vm, answer ->
            vm.pasteEq("GraphicEQ: 20 0; 1000 3")
            vm.receiveFromMatch(EqDocument(-1.0, listOf(EqBandDto("PK", 2000.0, 1.5, 1.0, true))), "IEM fit", toConnected = false)
            answer()
            assertEquals("IEM fit", vm.ui.value.handed!!.title)
        }
    }

    @Test
    fun aPasteWithNoBandsGivesTheEnginesReason() = slowPaste { vm, answer ->
        vm.pasteEq("GraphicEQ: bad")
        answer()
        assertEquals("Wavelet curve not read: too short.", vm.ui.value.message)
    }
}
