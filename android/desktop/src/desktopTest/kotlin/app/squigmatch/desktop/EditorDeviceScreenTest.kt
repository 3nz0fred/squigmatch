package app.squigmatch.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.DeviceTransportClient
import app.squigmatch.shared.device.HwProbeDto
import app.squigmatch.shared.device.HwReadSlotDto
import app.squigmatch.shared.device.SharedDeviceEntry
import app.squigmatch.shared.device.SharedDeviceUi
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.ui.SharedDeviceScreen
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.ui.SharedEqEditorScreen
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.presets.SharedPresetsUi
import app.squigmatch.shared.presets.SharedPresetsViewModel
import app.squigmatch.shared.presets.ui.SharedPresetsScreen
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

private const val LONG_NAME = "Thieaudio Monarch MkIV Anniversary Edition"

/** The EQ editor, Device EQ and Presets screens of the v2 layout: what their buttons call, and pictures. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class EditorDeviceScreenTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val services = inMemoryPlatformServices()

    @AfterEach fun cleanUp() = scope.cancel()

    private val calls = mutableListOf<Pair<String, List<Any?>>>()
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            return when (fn) {
                "presets_save" -> """{"id":7,"name":"${args[0]}","eq":{"preamp":0,"bands":[]},"kind":""}"""
                "presets_list", "eq_history_list" -> "[]"
                "eq_export" -> """{"name":"eq.txt","text":"Preamp: -4 dB"}"""
                "eq_from_text" -> """{"preamp":-3,"bands":[{"type":"PK","fc":1000,"gain":3,"q":1,"enabled":true}]}"""
                else -> "{}"
            }
        }
    })

    /** Counts everything that would change a device. */
    private class Client : DeviceTransportClient {
        val changes = mutableListOf<String>()
        val reads = mutableListOf<String>()
        override fun list(readDescriptors: Boolean) = emptyList<SharedDeviceEntry>()
        override fun presence() = emptyList<SharedDeviceEntry>()
        override fun read(device: SharedDeviceEntry) = HwReadDto()
        override fun readAll(device: SharedDeviceEntry) = HwReadDto()
        override fun readSlot(device: SharedDeviceEntry, slotId: Int) = HwReadSlotDto().also { reads += "readSlot $slotId" }
        override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String) = HwWriteDto().also { changes += "write $slot" }
        override fun select(device: SharedDeviceEntry, slot: Int) = HwSlotDto().also { changes += "select $slot" }
        override fun enable(device: SharedDeviceEntry, on: Boolean) = HwEnableDto().also { changes += "enable" }
        override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?) = HwRestoreDto().also { changes += "restore" }
        override fun dac(device: SharedDeviceEntry) = JsonObject(emptyMap())
        override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String) = JsonObject(emptyMap()).also { changes += "dac" }
        override fun probe(device: SharedDeviceEntry) = HwProbeDto()
        override fun report(device: SharedDeviceEntry, extra: String) = ""
    }

    private class Scene(val scene: ImageComposeScene) {
        var t = 0L
        fun settle(frames: Int = 14) { repeat(frames) { scene.render(t); t += 50_000_000L } }
        private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence { yield(this@walk); children.forEach { yieldAll(it.walk()) } }
        fun labelled(label: String): SemanticsNode? = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }.firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun node(label: String) = labelled(label) ?: error("no \"$label\" on the page")
        fun enabled(label: String) = SemanticsProperties.Disabled !in node(label).config
        fun click(label: String) {
            (node(label).config.getOrNull(SemanticsActions.OnClick)?.action ?: error("\"$label\" cannot be clicked"))()
            settle()
        }
        /** The last of several controls with one label: the dialog's, over the page's. */
        fun clickLast(label: String) {
            val all = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }.filter { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true && n.config.getOrNull(SemanticsActions.OnClick) != null
            }
            assertTrue(all.size > 1, "a second \"$label\" over the page")
            all.last().config[SemanticsActions.OnClick].action!!()
            settle()
        }
        fun shoot(name: String) {
            val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
            val root = generateSequence(start) { it.parentFile }.first { File(it, "squigmatch_mobile/bridge.py").exists() }
            val dir = File(root, ".design/overhaul/task15").also { it.mkdirs() }
            File(dir, "$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
    }

    private fun scene(width: Int, height: Int, content: @Composable () -> Unit, block: Scene.() -> Unit) {
        val s = Scene(ImageComposeScene(width, height, Density(1f), content = content))
        try { s.settle(); s.block() } finally { s.scene.close() }
    }

    private fun matchVm(kind: String) =
        MatchViewModel(engine, scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, services.settings.appSettings())

    private fun window(
        width: Int, height: Int, tab: Int, mode: SmMode, material: SmMaterial,
        eq: SharedEqEditorViewModel? = null, device: SharedDeviceViewModel? = null, presets: SharedPresetsViewModel? = null,
        iem: MatchViewModel = matchVm("iem"), block: Scene.() -> Unit,
    ) {
        val hp = matchVm("headphone")
        scene(width, height, {
            MatchApp(
                iem, hp, engine, services, Appearance(Appearance.spec("ocean"), mode, material), initialTab = tab,
                eqEditorViewModel = eq ?: editor(), deviceViewModel = device ?: deviceVm(SharedDeviceUi()),
                presetsViewModel = presets ?: presetsVm(),
            )
        }, block)
    }

    private fun phone(width: Int, mode: SmMode, material: SmMaterial, height: Int = 1900, content: @Composable () -> Unit, block: Scene.() -> Unit) =
        scene(width, height, {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Phone, DesktopFonts) {
                    SmBackdrop(blur = false, windowBacked = false) { content() }
                }
            }
        }, block)

    private fun editor(title: String = "$LONG_NAME to Blessing 3") = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined).also { vm ->
        vm.applyPreset(EqShapes.library().presets.first { it.id == "club" })
        vm.loadDocument(
            EqDocument(-5.2, List(10) { EqBandDto(if (it == 0) "LSC" else if (it == 9) "HSC" else "PK", 32.0 * 1.9.pow(it), if (it % 2 == 0) 2.5 else -2.0, 0.7 + it * 0.4, true) }),
            title,
        )
        vm.select(3)
    }

    private val freqs = List(96) { 20.0 * 1000.0.pow(it / 95.0) }
    private fun curve(lo: Double, mid: Double, hi: Double) = freqs.map { f ->
        fun bump(at: Double, width: Double) = exp(-((ln(f) - ln(at)) / width).pow(2))
        lo * bump(85.0, 0.9) + mid * bump(1200.0, 0.65) + hi * bump(11000.0, 0.7)
    }

    private val slots = listOf(DeviceSlotDto(0, "Jazz", writable = false), DeviceSlotDto(1, "Pop", writable = false)) +
        listOf(160, 161, 162).mapIndexed { i, id -> DeviceSlotDto(id, "USER${i + 1}", writable = true) }
    private val ka15 = SharedDeviceEntry(
        name = "usb://ka15", path = "usb://ka15", vid = 0x2972, pid = 0x0104, product = "FiiO KA15", manufacturer = "FiiO",
        serial = "SN1", audio = true, bluetooth = false, connected = true, permitted = true, raw = "{}",
        info = DeviceInfoDto(
            key = "k", product = "FiiO KA15", model = "FiiO KA15", supported = true, maxBands = 10, types = listOf("PK", "LSC", "HSC"),
            slots = slots, pregainMin = -12.0, pregainMax = 12.0, qMin = 0.25, qMax = 10.0, disabledSlot = 240, canDisable = true,
        ),
    )
    private val bands = List(10) { EqBandDto(if (it == 0) "LSC" else if (it == 9) "HSC" else "PK", 105.0 * 1.68.pow(it), if (it % 2 == 0) 2.5 else -2.0, 1.1, true) }

    private fun connected() = SharedDeviceUi(
        devices = listOf(ka15), selected = ka15.name, scanned = true, activeSlot = 160, shownSlot = 160, compare = setOf(0),
        read = HwReadDto(slot = 160, eq = EqDocument(-4.2, bands), pregain = -4.2, freqs = freqs, curveDb = curve(2.8, -2.2, 3.2), slots = slots, disabledSlot = 240),
        readAt = "20:58", freqs = freqs, message = "Read USER1.",
        known = mapOf(0 to app.squigmatch.shared.device.KnownSlotDto(slot = 0, eq = EqDocument(-3.0, bands.take(5)), pregain = -3.0, curveDb = curve(0.8, 2.0, 3.5))),
    )

    private val client = Client()
    private fun deviceVm(ui: SharedDeviceUi) = SharedDeviceViewModel(engine, client, scope, Dispatchers.Unconfined, initialState = ui)

    private fun deviceButtons(ui: SharedDeviceUi, block: Scene.(SharedDeviceViewModel) -> Unit) {
        val device = deviceVm(ui)
        window(1440, 900, 4, SmMode.Dark, SmMaterial.Flat, device = device) { block(device) }
    }

    /** The EQ waiting to be written, so that the two write buttons are live. */
    private fun withEqChosen() = connected().copy(
        handed = app.squigmatch.shared.device.QuickLoadSource("handed", "Mine", "10 bands", EqDocument(-4.0, bands)), selectedQuickId = "handed",
    )

    @Test fun makeActiveSwitchesToTheShownSlot() = deviceButtons(connected().copy(shownSlot = 161)) {
        click("Make active")
        assertEquals(listOf("select 161"), client.changes)
        assertEquals(emptyList<String>(), client.reads)
    }

    @Test fun readSlotOnlyReadsTheShownSlot() = deviceButtons(connected()) {
        click("Read slot")
        assertEquals(listOf("readSlot 160"), client.reads)
        assertEquals(emptyList<String>(), client.changes)
    }

    @Test fun resetToFlatAsksFirst() = deviceButtons(connected()) { device ->
        click("Reset to flat")
        assertEquals(app.squigmatch.shared.device.SharedDeviceAsk.Reset(160), device.ui.value.ask)
        assertNull(device.ui.value.plan)
        assertEquals(emptyList<String>(), client.changes)
    }

    @Test fun undoTakesBackTheLastAction() {
        val entry = app.squigmatch.shared.device.UndoEntry("k", "back to USER2", app.squigmatch.shared.device.UndoAction.GoBackTo(161))
        deviceButtons(connected().copy(undo = app.squigmatch.shared.device.UndoStack().push(entry))) {
            click(app.squigmatch.shared.device.undoLabel(entry.text))
            assertEquals(listOf("select 161"), client.changes)
        }
    }

    @Test fun restoreBackupListsTheBackupsAndAsks() = deviceButtons(connected()) { device ->
        click("Restore backup")
        assertTrue(calls.any { it.first == "hw_backups" })
        assertTrue(device.ui.value.ask is app.squigmatch.shared.device.SharedDeviceAsk.Restore)
        assertEquals(emptyList<String>(), client.changes)
    }

    @Test fun writeShowsThePlanAndOnlyItsOwnButtonWrites() = deviceButtons(withEqChosen()) { device ->
        click("Write to USER1")
        assertTrue(calls.any { it.first == "hw_plan" })
        assertEquals("Mine", device.ui.value.plan?.label)
        assertEquals(160, device.ui.value.plan?.slot)
        assertEquals(160, device.ui.value.plan?.slot)
        assertEquals(emptyList<String>(), client.changes)
        clickLast("Write to USER1")
        assertEquals(listOf("write 160"), client.changes)
    }

    @Test fun previewAndWriteShowsThePlanFirst() = deviceButtons(withEqChosen()) { device ->
        click("Preview & write \u201cMine\u201d")
        assertEquals("Mine", device.ui.value.plan?.label)
        assertEquals(160, device.ui.value.plan?.slot)
        assertEquals(emptyList<String>(), client.changes)
    }

    @Test fun theDeviceHeroSaysTheQRangeTheEngineSent() {
        deviceButtons(connected()) { assertNotNull(labelled("Q 0.25\u201310")) }
        val sent = EngineJson.json.decodeFromString(DeviceInfoDto.serializer(), """{"q_min":0.4,"q_max":8}""")
        assertEquals(0.4, sent.qMin); assertEquals(8.0, sent.qMax)
        deviceButtons(connected().copy(devices = listOf(ka15.copy(info = ka15.info.copy(qMin = 0.0, qMax = 0.0))))) {
            assertNull(labelled("Q 0\u20130"), "no limits sent, no chip")
        }
    }

    @Test fun startShapeToneSaveAndColoursAreAllOnTheFirstScreenAt1366x768() {
        window(1366, 768, 3, SmMode.Dark, SmMaterial.Glass) {
            for (label in listOf("Start from", "My fit", "Saved or online", "Import file", "Paste", "Blank", "Shape", "Flat", "L", "Strength", "Tone", "Low volume",
                "Turn into bands", "Duplicate band", "Save and share", "Wavelet\u2026", "Mono accent", "Edit colours\u2026")) {
                val n = node(label)
                assertEquals(n.size.height.toFloat(), n.boundsInRoot.height, 0.5f, "\"$label\" is whole without scrolling")
                assertTrue(n.boundsInRoot.height > 0f && n.boundsInRoot.bottom <= 768f, "\"$label\" at ${n.boundsInRoot}")
            }
            for (label in listOf("Copy APO", "Copy AutoEQ", "Save APO", "Save AutoEQ", "Save Wavelet")) assertNotNull(labelled(label), label)
        }
    }

    private fun presetsVm(): SharedPresetsViewModel {
        val list = listOf(
            PresetDto(JsonPrimitive(1), "$LONG_NAME to Blessing 3", EqDocument(-3.1, bands.take(4)), kind = "iem", favourite = true),
            PresetDto(JsonPrimitive(2), "HD600 Studio Neutral", EqDocument(-1.8, bands.take(3)), kind = "headphone"),
        )
        return SharedPresetsViewModel(engine, scope, Dispatchers.Unconfined, initialState = SharedPresetsUi(library = list, items = list, selectedPreset = list.first()))
    }

    /** An IEM match with both sides loaded, for "Show pair". */
    private fun matched(): MatchViewModel {
        val state = EngineState(
            curves = app.squigmatch.shared.Curves(
                freqs = freqs.map { it.toFloat() },
                src = curve(6.0, -1.0, -6.0).map { it.toFloat() }, tgt = curve(3.0, 3.0, -2.0).map { it.toFloat() },
            ),
        )
        val bridge = object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "load_index" -> """{"count":1}"""
                "progress" -> ""
                "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                else -> EngineJson.json.encodeToString(EngineState.serializer(), state)
            }
        }
        return MatchViewModel(Engine(bridge), scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, services.settings.appSettings())
            .also { it.ensureStarted() }
    }

    @Test fun savingAsAPresetSendsTheEditorsEqUnderTheTypedName() {
        window(1440, 900, 3, SmMode.Dark, SmMaterial.Glass, eq = editor("Mine")) {
            click("Save as preset\u2026")
            click("Save")
            val saved = calls.single { it.first == "presets_save" }
            assertEquals("Mine", saved.second[0])
            assertTrue("\"bands\"" in saved.second[1] as String)
        }
    }

    @Test fun thePresetsLibraryButtonOpensThePresetsTab() {
        window(1440, 900, 3, SmMode.Dark, SmMaterial.Glass) {
            click("Saved or online")
            assertNotNull(labelled("My Library"))
        }
    }

    @Test fun showPairSaysWhyItIsOffWithoutAMatchAndDrawsTheLegendWithOne() {
        window(1440, 900, 3, SmMode.Dark, SmMaterial.Glass) {
            assertNotNull(labelled("Show pair: no match yet"))
            assertTrue(!enabled("Show pair switch"))
            assertNull(labelled("Source + EQ"))
        }
        window(1440, 900, 3, SmMode.Dark, SmMaterial.Glass, iem = matched()) {
            assertNotNull(labelled("Source + EQ")); assertNotNull(labelled("Target"))
            shoot("editor-1440-dark-glass-pair")
            click("Show pair switch")
            assertNull(labelled("Source + EQ"))
        }
    }

    @Test fun aMessageNeverHidesTheClippingWarning() {
        val eq = editor("Loud").also { it.setPreamp(0.0) }
        window(1100, 760, 3, SmMode.Dark, SmMaterial.Flat, eq = eq) {
            eq.say("Saved eq.txt.")
            settle()
            assertNotNull(labelled("Saved eq.txt."))
            assertNotNull(labelled(app.squigmatch.shared.eq.ui.peakStatus(eq.ui.value)))
            assertTrue("Clipping by" in app.squigmatch.shared.eq.ui.peakStatus(eq.ui.value))
            click("Avoid clipping switch")
            assertTrue(eq.ui.value.autoClip)
            assertTrue(eq.ui.value.clippingDb <= 0.05)
        }
    }

    @Test fun editCopyAndPasteOnTheDeviceScreenNeverChangeTheDevice() {
        val device = deviceVm(connected())
        val eq = editor("Before")
        window(1440, 900, 4, SmMode.Dark, SmMaterial.Glass, eq = eq, device = device) {
            click("Copy EQ")
            assertEquals("Preamp: -4 dB", services.clipboard.readText())
            click("Paste EQ")
            assertEquals("Pasted EQ", device.ui.value.handed?.title)
            assertEquals("handed", device.ui.value.selectedQuickId)
            assertNull(device.ui.value.plan, "pasting asks for nothing")
            click("Edit in EQ editor")
            assertEquals("FiiO KA15 \u00b7 USER1", eq.ui.value.title)
            assertEquals(10, eq.ui.value.eq.bands.size)
        }
        assertEquals(emptyList<String>(), client.changes)
        assertTrue(calls.none { it.first in setOf("hw_write", "hw_select", "hw_enable", "hw_restore", "hw_dac_set", "hw_plan") })
    }

    @Test fun theDeviceScreenKeepsUndoAndSaysThereAreNoDacSettings() {
        window(1440, 900, 4, SmMode.Dark, SmMaterial.Glass, device = deviceVm(connected())) {
            assertTrue(!enabled("Undo"))
            assertTrue(enabled("Restore backup"))
            assertNotNull(labelled("Dump for support")); assertNotNull(labelled("Copy device report"))
            assertNotNull(labelled("The FiiO KA15 reports no DAC settings to change."))
            assertNotNull(labelled("Factory presets \u2014 read only"))
            assertTrue(!enabled("Make active"), "the shown slot is already playing")
        }
    }

    @Test fun pictures() {
        for ((w, h) in listOf(1100 to 760, 1440 to 900, 1920 to 1080)) {
            for ((look, mode, material) in listOf(
                Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("light-flat", SmMode.Light, SmMaterial.Flat),
            )) {
                window(w, h, 3, mode, material, iem = matched()) { shoot("editor-$w-$look") }
                window(w, h, 4, mode, material, device = deviceVm(connected())) { shoot("device-$w-$look") }
                window(w, h, 5, mode, material) { shoot("presets-$w-$look") }
            }
        }
        window(1440, 900, 3, SmMode.Black, SmMaterial.Flat, eq = editor().also { it.setViewMode(0) }) { shoot("editor-1440-black-knobs") }
        window(1100, 760, 4, SmMode.Black, SmMaterial.Glass) { shoot("device-1100-black-nodevice") }
        for (w in listOf(360, 412)) {
            val device = deviceVm(connected())
            val eq = editor()
            val presets = presetsVm()
            phone(w, SmMode.Dark, SmMaterial.Glass, content = { SharedDeviceScreen(device) }) { shoot("phone-device-$w") }
            phone(w, SmMode.Light, SmMaterial.Flat, 900, content = { SharedEqEditorScreen(eq, onSettings = {}, layout = MatchLayout.Narrow) }) { shoot("phone-editor-$w") }
            phone(w, SmMode.Dark, SmMaterial.Flat, content = { SharedPresetsScreen(presets) }) { shoot("phone-presets-$w") }
        }
    }
}
