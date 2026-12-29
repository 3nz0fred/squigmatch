package app.squigmatch.desktop

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.DacOptionDto
import app.squigmatch.shared.device.DacSpecDto
import app.squigmatch.shared.device.KnownSlotDto
import app.squigmatch.shared.device.ui.PhoneDevice
import app.squigmatch.shared.device.ui.PhoneDeviceActions
import app.squigmatch.shared.device.ui.PhoneDeviceScreen
import app.squigmatch.shared.device.ui.PhoneDeviceUi
import app.squigmatch.shared.device.ui.PhoneWaiting
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.ln
import kotlin.math.sin

/** The phone Device EQ screen: what each control calls, when a write is allowed, and pictures in .design/overhaul/look-v2/task16/. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class PhoneDeviceScreenTest {
    private val ocean = Appearance.spec("ocean")

    /** Records every call as "name(args)". */
    private class Recorder : PhoneDeviceActions {
        val calls = mutableListOf<String>()
        private fun log(s: String) { calls += s }
        override fun refresh() = log("refresh")
        override fun setShowAll(on: Boolean) = log("setShowAll($on)")
        override fun setBluetooth(on: Boolean) = log("setBluetooth($on)")
        override fun select(name: String) = log("select($name)")
        override fun requestPermission(name: String) = log("requestPermission($name)")
        override fun copyReport() = log("copyReport")
        override fun dumpForSupport() = log("dumpForSupport")
        override fun read() = log("read")
        override fun readAll() = log("readAll")
        override fun readSlot(slot: Int) = log("readSlot($slot)")
        override fun setEnabled(on: Boolean) = log("setEnabled($on)")
        override fun undo() = log("undo")
        override fun restore() = log("restore")
        override fun show(slot: Int) = log("show($slot)")
        override fun activate(slot: Int) = log("activate($slot)")
        override fun toggleCompare(slot: Int) = log("toggleCompare($slot)")
        override fun rename(slot: Int) = log("rename($slot)")
        override fun paste(slot: Int?) = log("paste($slot)")
        override fun reset() = log("reset")
        override fun copyEq() = log("copyEq")
        override fun openInEditor(eq: EqDocument, model: String) = log("openInEditor(${eq.bands.size},$model)")
        override fun write(source: WriteSource) = log("write($source)")
        override fun setSource(source: WriteSource) = log("setSource($source)")
        override fun writePreset(preset: PresetDto, slot: Int?) = log("writePreset(${preset.name},$slot)")
        override fun writeHistory(entry: EqHistoryEntryDto, slot: Int?) = log("writeHistory(${entry.label},$slot)")
        override fun refreshQuickLoad() = log("refreshQuickLoad")
        override fun clearHistory() = log("clearHistory")
        override fun setDac(name: String, valueJson: String) = log("setDac($name,$valueJson)")
        override fun retryError() = log("retryError")
        override fun dismissError() = log("dismissError")
        override fun cancelWaiting() = log("cancelWaiting")
    }

    // ------------------------------------------------------------------ fixtures

    private val freqs = (0..127).map { 20.0 * Math.pow(1000.0, it / 127.0) }
    private fun curve(seed: Double) = freqs.map { 4.0 * sin(ln(it) * seed) }
    private fun bands(n: Int = 10) = List(n) {
        EqBandDto(if (it == 0) "LSC" else if (it == n - 1) "HSC" else "PK", if (it == 8) 11862.0 else 32.0 * Math.pow(1.9, it.toDouble()), if (it % 2 == 0) 2.5 else -12.0, 0.7 + it * 0.4, true)
    }
    private val slots = listOf(
        DeviceSlotDto(0, "Jazz", false), DeviceSlotDto(1, "Pop", false),
        DeviceSlotDto(160, "USER1", true), DeviceSlotDto(161, "USER2", true), DeviceSlotDto(162, "USER3", true),
    )
    private val ka15Info = DeviceInfoDto(
        key = "ka15", product = "FiiO KA15", model = "KA15", supported = true, maxBands = 10, slots = slots,
        disabledSlot = 240, canDisable = true, pregainMin = -12.0, pregainMax = 12.0,
    )
    private val ka15 = PhoneDevice("usb1", "FiiO KA15", "2972:0104", permitted = true, info = ka15Info)
    private val btr17 = PhoneDevice(
        "bt1", "FiiO BTR17", "Bluetooth 40:ED:00:00:00:00", permitted = true, bluetooth = true, connected = false, needsAudio = true,
        info = ka15Info.copy(key = "btr17", product = "FiiO BTR17", model = "BTR17", note = "Bluetooth EQ is read over GAIA."),
    )
    private val eq = EqDocument(-4.0, bands())

    private fun ui(
        device: PhoneDevice? = ka15, devices: List<PhoneDevice> = listOfNotNull(device, btr17.takeIf { device == ka15 }),
    ) = PhoneDeviceUi(
        scanned = true, devices = devices, hiddenCount = devices.size, selected = device?.name,
        read = HwReadDto(slot = 160, eq = eq, pregain = -4.0, freqs = freqs, curveDb = curve(1.3)), readAt = "14:02",
        activeSlot = 160, shownSlot = 160, freqs = freqs,
        known = mapOf(0 to KnownSlotDto(0, EqDocument(-6.0, bands(5)), -6.0, "2026-12-03T17:45:05", "read", curve(0.7))),
        sources = listOf(WriteSource.EditorEq, WriteSource.IemFit), source = WriteSource.IemFit, nowIso = "2026-12-23T12:00:00",
    )

    // ------------------------------------------------------------------ harness

    private inner class Page(val scene: ImageComposeScene, val rec: Recorder, private val state: MutableState<PhoneDeviceUi>) {
        private var t = 0L
        fun show(ui: PhoneDeviceUi) { state.value = ui; settle() }
        fun settle(frames: Int = 6) = repeat(frames) { t += 50_000_000L; scene.render(t) }
        fun walkAll(n: SemanticsNode): List<SemanticsNode> = walk(n).toList()
        fun colourOf(label: String): Color {
            val out = mutableListOf<TextLayoutResult>()
            all(label).first { SemanticsActions.GetTextLayoutResult in it.config }.config[SemanticsActions.GetTextLayoutResult].action!!(out)
            return out.single().layoutInput.style.color
        }
        private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
        fun all(label: String) = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }.filter { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun has(label: String) = all(label).isNotEmpty()
        fun node(label: String): SemanticsNode = all(label).let { found ->
            found.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } ?: found.firstOrNull() ?: error("no \"$label\" on the page")
        }
        fun enabled(label: String) = SemanticsProperties.Disabled !in node(label).config
        fun click(label: String) {
            (node(label).config.getOrNull(SemanticsActions.OnClick)?.action ?: error("\"$label\" cannot be clicked"))()
            settle()
        }
        /** The click's calls, and no others. */
        fun calls(label: String, vararg expected: String) {
            rec.calls.clear()
            assertTrue(enabled(label), "\"$label\" is disabled")
            click(label)
            assertEquals(expected.toList(), rec.calls, label)
        }
        fun dead(label: String) {
            rec.calls.clear()
            assertTrue(!enabled(label), "\"$label\" should be disabled")
        }
    }

    private fun page(
        state: PhoneDeviceUi, width: Int = 360, height: Int = 2600, fontScale: Float = 1f,
        mode: SmMode = SmMode.Dark, material: SmMaterial = SmMaterial.Glass, block: Page.() -> Unit,
    ) {
        val rec = Recorder()
        val shown = mutableStateOf(state)
        val scene = ImageComposeScene(width, height, Density(1f, fontScale)) {
            SmTheme(ocean, mode, material, SmDensity.Phone, DesktopFonts) {
                SmBackdrop(blur = false, windowBacked = false) { PhoneDeviceScreen(shown.value, rec) }
            }
        }
        try {
            val p = Page(scene, rec, shown)
            p.settle(10)
            p.block()
        } finally { scene.close() }
    }

    private fun Page.shoot(name: String) {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.first { File(it, "squigmatch_mobile/bridge.py").exists() }
        val dir = File(root, ".design/overhaul/look-v2/task16").also { it.mkdirs() }
        settle()
        File(dir, "$name.png").writeBytes(scene.render(10_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    // ------------------------------------------------------------------ actions

    @Test fun theAppBarAndDeviceCardCallTheirActions() = page(ui()) {
        calls("Look for devices and read every slot again", "refresh")
        calls("FiiO BTR17 · off", "select(bt1)")
        calls("Turn the device's EQ on or off", "setEnabled(false)")
        calls("Show all USB devices", "setShowAll(true)")
        calls("Show Bluetooth devices", "setBluetooth(true)")
        calls("Copy device report", "copyReport")
        calls("Dump for support", "dumpForSupport")
        calls("Read active slot", "read")
        calls("Read all slots", "readAll")
        click("More diagnostics")
        assertEquals(2, all("Read all slots").size, "the menu offers it too")
    }

    @Test fun theSlotChipsAndSlotActionsCallTheirActions() = page(ui()) {
        calls("Slot USER2", "show(161)")
        assertTrue(has("Slot USER1, playing"), "TalkBack hears which slot is playing")
        calls("Slot Jazz, built in", "show(0)")
        calls("Edit in EQ editor", "openInEditor(10,KA15)")
        calls("Copy EQ", "copyEq")
        calls("Paste EQ", "paste(160)")
        calls("Reset to flat", "reset")
        calls("Rename", "rename(160)")
        calls("Restore backup", "restore")
        assertTrue(!has("Undo"), "no undo entry, no button")
        dead("Make active")
        dead("Read slot")
        click("Show built-in presets (2)")
        rec.calls.clear()
        val eyes = all("Compare Jazz on chart").filter { SemanticsProperties.Disabled !in it.config }
        assertEquals(1, eyes.size, "only the read slot that is not shown can be compared")
        eyes.single().config[SemanticsActions.OnClick].action!!()
        assertEquals(listOf("toggleCompare(0)"), rec.calls)
    }

    @Test fun anUnreadSlotOffersReadAndActivateAndUndoNamesWhatItUndoes() = page(ui().copy(shownSlot = 161, undoText = "switch back to USER1")) {
        calls("Read slot", "readSlot(161)")
        calls("Make active", "activate(161)")
        calls("Undo: switch back to USER1", "undo")
        dead("Edit in EQ editor")
        dead("Copy EQ")
        assertTrue(enabled("Paste EQ"), "a writable slot can be pasted to before it was read")
        assertTrue(enabled("Reset to flat"))
        assertTrue(has("Not read yet — activate it to read it"))
    }

    @Test fun aBuiltInPresetCannotBeWrittenAndTheWriteButtonNamesTheSlotItGoesTo() = page(ui().copy(shownSlot = 0)) {
        dead("Paste EQ")
        dead("Reset to flat")
        assertTrue(!has("Rename") || !enabled("Rename"))
        calls("Write to USER1", "write(IemFit)")
    }

    @Test fun theWriteGoesToTheShownWritableSlotAndTheButtonSaysSo() = page(ui().copy(shownSlot = 161, names = mapOf(161 to "Commute"))) {
        calls("Write to Commute", "write(IemFit)")
        assertTrue(!has("Write to USER1"))
    }

    @Test fun quickLoadWritesToTheTargetSlot() = page(
        ui().copy(
            shownSlot = 161,
            savedPresets = listOf(PresetDto(JsonPrimitive(1), "Bass lift", eq)),
            recentHistory = listOf(EqHistoryEntryDto("h1", "Blessing 2", "match", "2026-12-20T10:00:00", 10, -3.0, eq)),
        ),
    ) {
        calls("Editor EQ", "setSource(EditorEq)")
        calls("Saved (1)", "refreshQuickLoad")
        calls("Write Bass lift to USER2", "writePreset(Bass lift,161)")
        assertTrue(has("Write to USER2"), "the row's button shows the slot")
        calls("Recent (1)", "refreshQuickLoad")
        calls("Write Blessing 2 to USER2", "writeHistory(Blessing 2,161)")
        calls("Clear history", "clearHistory")
    }

    @Test fun eqOffSaysSoAndOffersToTurnItOn() = page(ui().copy(activeSlot = 240, shownSlot = 240)) {
        calls("Turn EQ on", "setEnabled(true)")
        dead("Copy EQ")
        dead("Edit in EQ editor")
        assertTrue(has("EQ is currently turned off on this device."))
    }

    @Test fun aDeviceNotYetReadOffersToReadIt() = page(ui().copy(read = null, activeSlot = null, shownSlot = null, known = emptyMap(), readAt = null)) {
        calls("Read EQ from device", "read")
        assertTrue(!has("Turn the device's EQ on or off"), "no switch before the device was read")
        assertTrue(has("Press Read to see the EQ stored on the device."))
        calls("Write to USER1", "write(IemFit)")
    }

    @Test fun permissionUnsupportedBannerAndWaiting() {
        page(ui(ka15.copy(permitted = false)).copy(read = null)) {
            calls("Allow access", "requestPermission(usb1)")
            dead("Write")
            assertTrue(has("Allow access to FiiO KA15 above."))
            assertTrue(!has("Restore backup"))
        }
        page(ui(ka15.copy(info = ka15Info.copy(supported = false, note = "No EQ inside."))).copy(read = null)) {
            calls("Copy device report", "copyReport")
            calls("Dump for support", "dumpForSupport")
            dead("Write")
            assertTrue(has("FiiO KA15 isn't supported yet."))
            assertTrue(has("No EQ inside."))
        }
        page(ui().copy(errorBanner = "The device did not answer.", canRetryError = true, waiting = PhoneWaiting("Ready to send the last IEM fit", "Wait for the device to finish…"))) {
            calls("Retry", "retryError")
            calls("Dismiss", "dismissError")
            calls("Cancel", "cancelWaiting")
        }
    }

    @Test fun noDeviceExplainsAndOffersTheShortcut() = page(ui(null, emptyList()).copy(read = null, hiddenCount = 2)) {
        dead("Write")
        assertTrue(has("Plug in a USB DAC or dongle, or pair a Bluetooth one."))
        calls("Show all USB devices (2)", "setShowAll(true)")
    }

    @Test fun dacSettingsAreChanged() = page(
        ui().copy(
            dac = JsonObject(mapOf("filter" to JsonPrimitive(1))),
            dacSpecs = mapOf("filter" to DacSpecDto("Digital filter", listOf(DacOptionDto(JsonPrimitive(1), "Fast"), DacOptionDto(JsonPrimitive(2), "Slow")))),
        ),
    ) {
        click("Digital filter: Fast")
        calls("Slow", "setDac(filter,2)")
    }

    // ------------------------------------------------------------------ the guards

    @Test fun nothingThatWritesIsEnabledWhileTheDeviceIsBusy() {
        for (state in listOf(ui().copy(busy = "Writing…"), ui().copy(planning = "Fitting to the device…"))) {
            page(state.copy(shownSlot = 160, undoText = "switch back to USER2", savedPresets = listOf(PresetDto(JsonPrimitive(1), "Bass lift", eq)))) {
                for (label in listOf("Write to USER1", "Undo: switch back to USER2", "Restore backup", "Paste EQ", "Reset to flat", "Copy EQ",
                    "Edit in EQ editor", "Turn the device's EQ on or off", "Read all slots", "Read active slot", "Dump for support")) dead(label)
                assertTrue(has("Wait for the device to finish…"))
                click("Saved (1)")
                dead("Write Bass lift to USER1")
            }
        }
        // Show all USB devices and the device switcher wait for a conversation only, not for a fit preview
        page(ui().copy(busy = "Reading…")) { dead("Show all USB devices"); dead("FiiO BTR17 · off") }
        page(ui().copy(planning = "Fitting…")) { assertTrue(enabled("Show all USB devices")); assertTrue(enabled("FiiO BTR17 · off")) }
    }

    /** Every other guard, each in a state where the control is on the page and only busy/planning can be disabling it. */
    @Test fun theRestOfTheControlsWaitForTheDeviceToo() {
        val alive = mutableListOf<String>()
        fun Page.check(where: String, vararg labels: String) = labels.forEach { if (enabled(it)) alive += "$where: $it" }
        val entry = EqHistoryEntryDto("h1", "Blessing 2", "match", "2026-12-20T10:00:00", 10, -3.0, eq)
        val dac = ui().copy(
            dac = JsonObject(mapOf("filter" to JsonPrimitive(1))),
            dacSpecs = mapOf("filter" to DacSpecDto("Digital filter", listOf(DacOptionDto(JsonPrimitive(1), "Fast"), DacOptionDto(JsonPrimitive(2), "Slow")))),
        )
        for ((how, busy, planning) in listOf(Triple("busy", "Writing…", null), Triple("planning", null, "Fitting…"))) {
            fun PhoneDeviceUi.held() = copy(busy = busy, planning = planning)
            page(ui().copy(shownSlot = 161).held()) { check("$how, unread slot", "Read slot", "Make active") }
            page(ui().copy(activeSlot = 240, shownSlot = 240).held()) { check("$how, EQ off", "Turn EQ on") }
            page(ui().copy(read = null).held()) { check("$how, not read", "Read EQ from device") }
            page(ui(btr17).copy(read = null).held()) { check("$how, Bluetooth", "Connect & read EQ") }
            page(ui().copy(errorBanner = "No answer.", canRetryError = true).held()) { check("$how, error", "Retry") }
            page(ui().copy(recentHistory = listOf(entry)).held()) {
                click("Recent (1)")
                check("$how, recent", "Write Blessing 2 to USER1", "Clear history")
            }
            page(dac.held()) { check("$how, DAC", "Digital filter: Fast") }
        }
        assertEquals(emptyList<String>(), alive)
    }

    @Test fun aSavedOrRecentRowNeedsAWritableSlot() = page(
        ui(ka15.copy(info = ka15Info.copy(slots = slots.filter { !it.writable }))).copy(
            shownSlot = 0, activeSlot = 0, savedPresets = listOf(PresetDto(JsonPrimitive(1), "Bass lift", eq)),
            recentHistory = listOf(EqHistoryEntryDto("h1", "Blessing 2", "match", "2026-12-20T10:00:00", 10, -3.0, eq)),
        ),
    ) {
        click("Saved (1)")
        dead("Write Bass lift")
        click("Recent (1)")
        dead("Write Blessing 2")
    }

    // ------------------------------------------------------------------ layout

    @Test fun aBandThatIsOffSaysSoAndItsRowIsGreyed() {
        val bypassed = bands(3).mapIndexed { i, b -> if (i == 1) b.copy(type = "PK", fc = 1000.0, gain = 5.0, q = 3.21, enabled = false) else b }
        page(ui().copy(read = HwReadDto(slot = 160, eq = EqDocument(-4.0, bypassed), pregain = -4.0, freqs = freqs, curveDb = curve(1.3)))) {
            assertTrue(has("PK · off"))
            val grey = colourOf("PK · off")
            assertEquals(listOf(grey, grey, grey), listOf("1.00k", "+5.0", "3.21").map { colourOf(it) })
            assertNotEquals(grey, colourOf("0.70"), "a band that is on is not greyed")
        }
    }

    @Test fun aLongNameDoesNotCutOffThatADeviceIsOff() {
        val far = btr17.copy(title = longName)
        for (scale in listOf(1f, 1.3f)) page(ui(ka15, listOf(ka15, far)), fontScale = scale) {
            val chip = node("$longName · off").boundsInRoot
            val state = node("· off").boundsInRoot
            assertTrue(state.width > 10f && state.right <= chip.right, "$state in $chip")
        }
    }

    @Test fun theNoDeviceCardIsPaddedLikeTheOthers() = page(ui(null, emptyList()).copy(read = null)) {
        assertEquals(
            all("Show Bluetooth devices").first { SemanticsProperties.Text in it.config }.positionInRoot.x,
            all("No device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here.").single().positionInRoot.x,
        )
    }

    @Test fun aMessageComingOrGoingDoesNotMoveAScrolledPage() {
        val idle = ui()
        page(idle, height = 700) {
            scene.semanticsOwners.flatMap { walkAll(it.rootSemanticsNode) }.first { SemanticsActions.ScrollBy in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config }
                .config[SemanticsActions.ScrollBy].action!!(0f, 700f)
            settle(20)
            fun y() = node("Restore backup").positionInRoot.y
            val before = y()
            for (state in listOf(idle.copy(busy = "Reading…"), idle, idle.copy(errorBanner = "No answer."), idle, idle.copy(waiting = PhoneWaiting("Ready", "Wait")), idle)) {
                show(state)
                assertEquals(before, y(), "${state.busy} ${state.errorBanner} ${state.waiting}")
            }
        }
    }

    @Test fun aMessageIsSeenWhenThePageIsAtTheTop() = page(ui(), height = 700) {
        show(ui().copy(busy = "Reading…"))
        assertTrue(has("Reading…") && node("Reading…").boundsInRoot.height > 0f, "the progress card is on screen")
    }

    @Test fun aWriteNeedsASlotAndSomethingToWrite() {
        page(ui().copy(sources = emptyList(), source = null)) {
            dead("Write to USER1")
            assertTrue(has("Nothing ready yet: run a match, edit an EQ, or pick Saved or Recent."))
        }
        page(ui(ka15.copy(info = ka15Info.copy(slots = slots.filter { !it.writable }))).copy(shownSlot = 0, activeSlot = 0)) {
            dead("Write")
            assertTrue(has("This device has no slot that can be written."))
            dead("Paste EQ")
            dead("Reset to flat")
        }
    }

    @Test fun theEqSwitchCannotTurnOffADeviceThatCannotBeDisabled() {
        page(ui(ka15.copy(info = ka15Info.copy(canDisable = false)))) { dead("Turn the device's EQ on or off") }
        page(ui(ka15.copy(info = ka15Info.copy(canDisable = null, disabledSlot = null)))) { dead("Turn the device's EQ on or off") }
        page(ui(ka15.copy(info = ka15Info.copy(canDisable = false))).copy(activeSlot = 240)) { assertTrue(enabled("Turn the device's EQ on or off"), "it can always be turned back on") }
    }

    @Test fun aBluetoothDeviceHasNoDumpInTheDiagnostics() = page(ui(btr17).copy(read = null)) {
        dead("Dump for support")
        assertTrue(enabled("Connect & read EQ"))
        assertTrue(has("Bluetooth EQ is read over GAIA."))
    }

    @Test fun touchTargetsAreAtLeast48dp() = page(ui().copy(compare = setOf(0))) {
        click("Show built-in presets (2)")
        for (label in listOf("Slot USER1, playing", "Slot Jazz, built in, compared", "Write to USER1", "Remove Jazz from chart", "Hide Jazz", "Look for devices and read every slot again")) {
            // the laid-out size: touchBoundsInRoot is already widened to 48 dp by Compose
            val size = node(label).size
            assertTrue(size.height >= 48f && size.width >= 48f, "$label is $size")
        }
    }

    // ------------------------------------------------------------------ pictures

    private val longName = "Thieaudio Monarch MkIV Anniversary Edition"

    private fun states(): Map<String, PhoneDeviceUi> = mapOf(
        "ka15" to ui().copy(compare = setOf(0), undoText = "switch back to USER2"),
        "nodevice" to ui(null, emptyList()).copy(read = null, known = emptyMap()),
        "permission" to ui(ka15.copy(permitted = false)).copy(read = null, known = emptyMap()),
        "unsupported" to ui(ka15.copy(info = ka15Info.copy(supported = false, note = "This dongle keeps no EQ of its own."))).copy(read = null, known = emptyMap()),
        "btr17" to ui(btr17, listOf(ka15, btr17)).copy(read = null, activeSlot = null, shownSlot = null, known = emptyMap(), bluetooth = true),
        "busy" to ui().copy(busy = "Writing to USER1…", undoText = "switch back to USER2"),
        "unknown" to ui().copy(
            read = null, readAt = null, activeSlot = null, shownSlot = 160, known = emptyMap(), errorBanner = "The result of the last write is unknown. Read the device to see what it holds.", canRetryError = true,
        ),
        "long" to ui(ka15.copy(title = "FiiO KA15 $longName"), listOf(ka15.copy(title = "FiiO KA15 $longName"), btr17.copy(title = longName))).copy(
            read = HwReadDto(slot = 160, eq = EqDocument(-4.0, bands().mapIndexed { i, b -> if (i == 0 || i == 3) b.copy(enabled = false) else b }), pregain = -4.0, freqs = freqs, curveDb = curve(1.3)),
            names = mapOf(160 to longName.take(40), 0 to longName.take(40)), compare = setOf(0),
            undoText = "put back what ${longName.take(40)} held before the write",
            savedPresets = listOf(PresetDto(JsonPrimitive(1), longName, eq)),
        ),
    )

    @Test fun pictures() {
        val looks = listOf(
            Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("black-flat", SmMode.Black, SmMaterial.Flat),
            Triple("light-flat", SmMode.Light, SmMaterial.Flat),
        )
        for ((name, state) in states()) for (w in listOf(360, 412)) for (scale in listOf(1f, 1.3f)) for ((look, mode, material) in looks) {
            val tag = "$name-$w-${if (scale > 1f) "large" else "normal"}-$look"
            page(state, w, if (scale > 1f) 2900 else 2300, scale, mode, material) { shoot("full-$tag") }
            page(state, w, 800, scale, mode, material) { shoot("screen-$tag") }
            // the Saved rows, whose buttons name the slot, are one tap further
            if (name == "long") page(state, w, if (scale > 1f) 2900 else 2300, scale, mode, material) { click("Saved (1)"); shoot("saved-$tag") }
        }
    }
}
