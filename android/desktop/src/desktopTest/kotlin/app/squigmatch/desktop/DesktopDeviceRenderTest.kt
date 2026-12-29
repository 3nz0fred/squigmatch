package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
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
import app.squigmatch.shared.device.DeviceTransportClient
import app.squigmatch.shared.device.HwProbeDto
import app.squigmatch.shared.device.HwReadSlotDto
import app.squigmatch.shared.device.KnownSlotDto
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.SharedDeviceEntry
import app.squigmatch.shared.device.SharedDeviceUi
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.ui.SharedDeviceScreen
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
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
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

class DesktopDeviceRenderTest {
    private val ocean = Appearance.spec("ocean")

    private fun outDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() } ?: start
        return File(root, ".design/overhaul/phase6").also { it.mkdirs() }
    }

    private fun sampleFreqs(): List<Double> = List(96) { i -> 20.0 * (20_000.0 / 20.0).pow(i / 95.0) }

    private fun sampleCurve(freqs: List<Double>, boostLo: Double, dipMid: Double, liftHi: Double): List<Double> =
        freqs.map { f ->
            val lf = ln(f)
            boostLo * exp(-((lf - ln(85.0)) / 0.9).pow(2)) +
                dipMid * exp(-((lf - ln(1200.0)) / 0.65).pow(2)) +
                liftHi * exp(-((lf - ln(11000.0)) / 0.7).pow(2))
        }

    private fun cannedEngine(): Engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })

    private fun inertClient(): DeviceTransportClient = object : DeviceTransportClient {
        override fun list(readDescriptors: Boolean) = emptyList<SharedDeviceEntry>()
        override fun presence() = emptyList<SharedDeviceEntry>()
        override fun read(device: SharedDeviceEntry) = HwReadDto()
        override fun readAll(device: SharedDeviceEntry) = HwReadDto()
        override fun readSlot(device: SharedDeviceEntry, slotId: Int) = HwReadSlotDto()
        override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String) = HwWriteDto()
        override fun select(device: SharedDeviceEntry, slot: Int) = HwSlotDto()
        override fun enable(device: SharedDeviceEntry, on: Boolean) = HwEnableDto()
        override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?) = HwRestoreDto()
        override fun dac(device: SharedDeviceEntry) = JsonObject(emptyMap())
        override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String) = JsonObject(emptyMap())
        override fun probe(device: SharedDeviceEntry) = HwProbeDto()
        override fun report(device: SharedDeviceEntry, extra: String) = ""
    }

    private fun sampleUi(): Pair<SharedDeviceUi, List<QuickLoadSource>> {
        val freqs = sampleFreqs()
        val slots = listOf(
            DeviceSlotDto(0, "Jazz", writable = false),
            DeviceSlotDto(1, "Pop", writable = false),
            DeviceSlotDto(2, "Rock", writable = false),
            DeviceSlotDto(160, "USER1", writable = true),
            DeviceSlotDto(161, "USER2", writable = true),
            DeviceSlotDto(162, "USER3", writable = true),
        )
        val ka15 = SharedDeviceEntry(
            name = "usb://ka15", path = "usb://ka15", vid = 0x2972, pid = 0x0104,
            product = "FiiO KA15", manufacturer = "FiiO", serial = "SN1",
            audio = true, bluetooth = false, connected = true, permitted = true, raw = "{}",
            info = DeviceInfoDto(
                key = "usb:2972:0104:SN1", vid = 0x2972, pid = 0x0104, product = "FiiO KA15", model = "FiiO KA15",
                supported = true, maxBands = 10, types = listOf("PK", "LSC", "HSC", "LPQ", "HPQ", "BP", "AP"),
                slots = slots, pregainMin = -12.0, pregainMax = 12.0, disabledSlot = 240, canDisable = true,
            ),
        )
        val btr17 = SharedDeviceEntry(
            name = "bt://btr17", path = "bt:spp:AA:BB:CC:0", vid = 0, pid = 0,
            product = "FiiO BTR17", manufacturer = "FiiO", serial = "",
            audio = true, bluetooth = true, connected = false, permitted = true, raw = "{}",
            info = DeviceInfoDto(key = "bt:btr17", model = "FiiO BTR17", product = "FiiO BTR17", supported = true, maxBands = 10, slots = slots),
        )
        val nano = SharedDeviceEntry(
            name = "bt://nano", path = "bt:ble:11:22:33:1", vid = 0, pid = 0,
            product = "Retro Nano", manufacturer = "SnowSky", serial = "",
            audio = true, bluetooth = true, connected = false, permitted = true, raw = "{}",
            info = DeviceInfoDto(key = "bt:nano", model = "Retro Nano", product = "Retro Nano", supported = true, maxBands = 10, slots = slots),
        )
        val bands = listOf(
            EqBandDto("LSC", 105.0, 2.5, 0.71, true),
            EqBandDto("PK", 186.0, -1.5, 1.10, true),
            EqBandDto("PK", 420.0, -1.0, 1.40, true),
            EqBandDto("PK", 1284.0, -2.0, 1.37, true),
            EqBandDto("PK", 2490.0, 2.6, 1.33, true),
            EqBandDto("PK", 4800.0, -1.8, 2.20, true),
            EqBandDto("PK", 6998.0, -4.0, 2.81, true),
            EqBandDto("PK", 8181.0, 2.5, 6.52, true),
            EqBandDto("PK", 11862.0, 4.2, 5.00, true),
            EqBandDto("HSC", 10500.0, -3.0, 0.71, true),
        )
        val user1Eq = EqDocument(-4.2, bands)
        val user1Curve = sampleCurve(freqs, 2.8, -2.2, 3.2)
        val jazzCurve = sampleCurve(freqs, 0.8, 2.0, 3.5)
        val ui = SharedDeviceUi(
            devices = listOf(ka15, btr17, nano),
            selected = ka15.name,
            scanned = true,
            activeSlot = 160,
            shownSlot = 160,
            compare = setOf(0),
            read = HwReadDto(slot = 160, eq = user1Eq, pregain = -4.2, freqs = freqs, curveDb = user1Curve, slots = slots, disabledSlot = 240),
            readAt = "20:58",
            freqs = freqs,
            known = mapOf(
                0 to KnownSlotDto(slot = 0, eq = EqDocument(-3.0, bands.take(5)), pregain = -3.0, saved = "2026-12-21T19:10:00", source = "read", curveDb = jazzCurve),
                160 to KnownSlotDto(slot = 160, eq = user1Eq, pregain = -4.2, saved = "2026-12-21T20:58:00", source = "read", curveDb = user1Curve),
            ),
            names = mapOf(160 to "USER1", 161 to "USER2", 162 to "USER3"),
            selectedQuickId = "handed",
            handed = QuickLoadSource("handed", "IEM fit", "10 bands \u00b7 preamp \u22124.2 dB", user1Eq),
        )
        val sources = listOf(
            QuickLoadSource("iem", "IEM fit \u00b7 Blessing 2 \u2192 Monarch MkIV", "10 filters \u00b7 preamp \u22125.2 dB", user1Eq),
            QuickLoadSource("hp", "Headphone fit", "No headphone fit yet", null, enabled = false),
            QuickLoadSource("ed", "EQ editor \u00b7 Club", "4 bands \u00b7 preamp \u221210.2 dB", user1Eq),
        )
        return ui to sources
    }

    @Test
    fun renderPhase6DeviceScreens() {
        val dir = outDir()
        val engine = cannedEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        val (ui, sources) = sampleUi()
        val devVm = SharedDeviceViewModel(engine, inertClient(), scope, Dispatchers.Unconfined, initialState = ui)
        val iemVm = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
        val hpVm = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
        try {
            listOf(
                Triple("desktop-device-dark-glass.png", SmMode.Dark, SmMaterial.Glass),
                Triple("desktop-device-light-flat.png", SmMode.Light, SmMaterial.Flat),
            ).forEach { (name, mode, mat) ->
                val scene = ImageComposeScene(1440, 900, Density(1f)) {
                    MatchApp(
                        iem = iemVm,
                        headphones = hpVm,
                        engine = engine,
                        services = services,
                        appearance = Appearance(ocean, mode, mat),
                        initialTab = 4,
                        deviceViewModel = devVm,
                    )
                }
                try {
                    var t = 0L
                    repeat(12) { scene.render(t); t += 50_000_000L }
                    val img = scene.render(t)
                    val out = File(dir, name)
                    out.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    assertTrue(out.length() > 10_000)
                } finally {
                    scene.close()
                }
            }

            // Phone narrow render (390x844)
            val phoneScene = ImageComposeScene(390, 844, Density(1f)) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, SmDensity.Phone, DesktopFonts) {
                        SmBackdrop(blur = false, windowBacked = false) {
                            SharedDeviceScreen(vm = devVm, currentSources = sources)
                        }
                    }
                }
            }
            try {
                var t = 0L
                repeat(12) { phoneScene.render(t); t += 50_000_000L }
                val img = phoneScene.render(t)
                val out = File(dir, "phone-device-dark-glass.png")
                out.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                assertTrue(out.length() > 10_000)
            } finally {
                phoneScene.close()
            }
        } finally {
            scope.cancel()
        }
    }
}
