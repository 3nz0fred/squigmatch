package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.ui.SharedEqEditorScreen
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class DesktopEqEditorRenderTest {
    private val ocean = Appearance.spec("ocean")
    private val noopBridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    }

    /** All at once holds the window up when the tab opens: the graph comes first and the side panes fill a frame later. */
    @Test fun theSidePanesFillOneFrameAfterTheGraph() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = SharedEqEditorViewModel(Engine(noopBridge), scope, Dispatchers.Unconfined)
        vm.applyPreset(EqShapes.library().presets.first())
        val services = inMemoryPlatformServices()
        val open = mutableStateOf(false)
        val scene = ImageComposeScene(1440, 900, Density(1f)) {
            SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, SmDensity.Desktop, DesktopFonts) {
                if (open.value) CompositionLocalProvider(LocalPlatformServices provides services) { SharedEqEditorScreen(vm, layout = MatchLayout.Wide) }
            }
        }
        try {
            fun colours(image: Image, xs: IntRange): Int {
                val bmp = Bitmap.makeFromImage(image)
                return buildSet { for (x in xs step 2) for (y in 90 until 600 step 2) add(bmp.getColor(x, y)) }.size
            }
            scene.render(0L)
            open.value = true
            val first = scene.render(16_000_000L)
            val second = scene.render(32_000_000L)
            for (pane in listOf(30..280, 1170..1400)) {
                assertTrue(colours(first, pane) < 10, "pane $pane was filled at once")
                assertTrue(colours(second, pane) > 20, "pane $pane stayed empty")
            }
            assertTrue(colours(first, 400..1000) > 20, "the graph was not in the first frame")
        } finally { scene.close(); scope.cancel() }
    }

    @Test fun theEqEditorRendersInDarkGlassLightFlatAndPhone() {
        val out = File("../../.design/overhaul/phase5").apply { mkdirs() }
        val jobs = listOf(
            Triple("desktop-editor-dark-glass", SmMode.Dark, SmMaterial.Glass),
            Triple("desktop-editor-light-flat", SmMode.Light, SmMaterial.Flat),
        )
        for ((name, mode, mat) in jobs) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val engine = Engine(noopBridge)
            val services = inMemoryPlatformServices()
            val settings = services.settings.appSettings()
            val iem = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
            val hp = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
            val eqVm = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined)
            eqVm.applyPreset(EqShapes.library().presets.first { it.id == "club" })
            eqVm.toggleShape("air")
            val scene = ImageComposeScene(1440, 900, Density(1f)) {
                MatchApp(iem, hp, engine, services, Appearance(ocean, mode, mat), initialTab = 3, eqEditorViewModel = eqVm)
            }
            try {
                var t = 0L
                repeat(12) { scene.render(t); t += 50_000_000L }
                val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(out, "$name.png").writeBytes(png)
                val bmp = Bitmap.makeFromImage(Image.makeFromEncoded(png))
                assertEquals(1440, bmp.width); assertEquals(900, bmp.height)
                val colours = HashSet<Int>()
                for (x in 0 until 1440 step 8) for (y in 0 until 900 step 8) colours += bmp.getColor(x, y)
                assertTrue(colours.size > 100, "$name drew ${colours.size} colours")
            } finally { scene.close(); scope.cancel() }
        }

        // Phone render
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val eqVm = SharedEqEditorViewModel(Engine(noopBridge), scope, Dispatchers.Unconfined)
        eqVm.applyPreset(EqShapes.library().presets.first { it.id == "club" })
        val phoneScene = ImageComposeScene(390, 844, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, density = SmDensity.Phone, fonts = DesktopFonts) {
                    SharedEqEditorScreen(eqVm, onSettings = {}, onSendToDevice = {}, layout = MatchLayout.Narrow)
                }
            }
        }
        try {
            var t = 0L
            repeat(12) { phoneScene.render(t); t += 50_000_000L }
            val png = phoneScene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "phone-editor-dark-glass.png").writeBytes(png)
            assertEquals(390, Bitmap.makeFromImage(Image.makeFromEncoded(png)).width)
        } finally { phoneScene.close(); scope.cancel() }
    }
}
