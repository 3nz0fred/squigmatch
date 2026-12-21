package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.SidecarDeviceClient
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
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
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class DesktopPhase7RenderTest {
    private val ocean = Appearance.spec("ocean")
    private val noopBridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "apo_desk_status" -> """{"found":true,"config_dir":"C:\\Program Files\\EqualizerAPO\\config","default_file":"","outputs":[]}"""
            else -> "{}"
        }
    }

    private fun outDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() } ?: start
        return File(root, ".design/overhaul/phase7").also { it.mkdirs() }
    }

    private fun samplePresets(): List<PresetDto> {
        val b1 = listOf(
            EqBandDto("LSC", 105.0, 3.0, 0.71, true),
            EqBandDto("PK", 320.0, -1.5, 1.2, true),
            EqBandDto("PK", 2400.0, 2.2, 1.5, true),
            EqBandDto("HSC", 8500.0, 1.8, 0.71, true),
        )
        val b2 = listOf(
            EqBandDto("LSC", 90.0, 5.5, 0.71, true),
            EqBandDto("PK", 1200.0, -2.0, 1.1, true),
            EqBandDto("PK", 6500.0, -3.0, 3.2, true),
            EqBandDto("HSC", 11000.0, 2.5, 0.71, true),
        )
        return listOf(
            PresetDto(JsonPrimitive(1), "Blessing 2 \u2192 Monarch MkIV", EqDocument(-3.1, b1), kind = "iem", favourite = true),
            PresetDto(JsonPrimitive(2), "Warm Basshead", EqDocument(-5.6, b2), kind = "iem", favourite = false),
            PresetDto(JsonPrimitive(3), "HD600 Studio Neutral", EqDocument(-1.8, b1.take(3)), kind = "headphone", favourite = true),
        )
    }

    @Test
    fun renderPhase7PresetsAndSettings() {
        val dir = outDir()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = Engine(noopBridge)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        val iemVm = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
        val hpVm = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
        val devVm = SharedDeviceViewModel(engine, SidecarDeviceClient(engine), scope, Dispatchers.Unconfined)
        val list = samplePresets()
        val presetsVm = SharedPresetsViewModel(
            engine, scope, Dispatchers.Unconfined,
            initialState = SharedPresetsUi(library = list, items = list, selectedPreset = list.first()),
        )
        try {
            // Desktop Presets Dark Glass
            val pScene = ImageComposeScene(1440, 900, Density(1f)) {
                MatchApp(
                    iem = iemVm, headphones = hpVm, engine = engine, services = services,
                    appearance = Appearance(ocean, SmMode.Dark, SmMaterial.Glass),
                    initialTab = 5, deviceViewModel = devVm, presetsViewModel = presetsVm,
                )
            }
            try {
                var t = 0L; repeat(12) { pScene.render(t); t += 50_000_000L }
                val f = File(dir, "desktop-presets-dark-glass.png")
                f.writeBytes(pScene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                assertTrue(f.length() > 10_000)
            } finally { pScene.close() }

            // Desktop Settings Dark Glass & Light Flat
            listOf(
                Triple("desktop-settings-dark-glass.png", SmMode.Dark, SmMaterial.Glass),
                Triple("desktop-settings-light-flat.png", SmMode.Light, SmMaterial.Flat),
            ).forEach { (name, mode, mat) ->
                val sScene = ImageComposeScene(1440, 900, Density(1f)) {
                    MatchApp(
                        iem = iemVm, headphones = hpVm, engine = engine, services = services,
                        appearance = Appearance(ocean, mode, mat),
                        initialTab = 5, deviceViewModel = devVm, presetsViewModel = presetsVm,
                        initialSettingsOpen = true,
                    )
                }
                try {
                    var t = 0L; repeat(12) { sScene.render(t); t += 50_000_000L }
                    val f = File(dir, name)
                    f.writeBytes(sScene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    assertTrue(f.length() > 10_000)
                } finally { sScene.close() }
            }

            // Phone Presets Dark Glass
            val phScene = ImageComposeScene(390, 844, Density(1f)) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, SmDensity.Phone, DesktopFonts) {
                        SmBackdrop(blur = false, windowBacked = false) {
                            SharedPresetsScreen(presetsVm)
                        }
                    }
                }
            }
            try {
                var t = 0L; repeat(12) { phScene.render(t); t += 50_000_000L }
                val f = File(dir, "phone-presets-dark-glass.png")
                f.writeBytes(phScene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                assertTrue(f.length() > 10_000)
            } finally { phScene.close() }
        } finally {
            scope.cancel()
        }
    }
}
