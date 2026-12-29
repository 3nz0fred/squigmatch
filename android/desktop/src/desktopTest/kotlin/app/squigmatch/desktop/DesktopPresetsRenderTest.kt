package app.squigmatch.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.presets.ImportReport
import app.squigmatch.shared.presets.SharedPresetsUi
import app.squigmatch.shared.presets.SharedPresetsViewModel
import app.squigmatch.shared.presets.ui.SharedPresetsScreen
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The desktop preset library: import, export, kind chips and credits. Pictures: .design/overhaul/presets. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class DesktopPresetsRenderTest {
    private val out = File("../../.design/overhaul/presets").apply { mkdirs() }

    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = error("unexpected $fn")
    })

    private fun preset(id: Int, name: String, kind: String) = PresetDto(
        id = JsonPrimitive(id), name = name, kind = kind, favourite = id == 1,
        eq = EqDocument(preamp = -4.2, bands = listOf(EqBandDto("LSC", 105.0, 4.0, 0.7), EqBandDto("PK", 2800.0, -3.0, 1.6), EqBandDto("PK", 8000.0, 2.0, 2.0))),
    )

    private val list = listOf(preset(1, "Blessing 2 to Monarch", "iem"), preset(2, "HD 650 to HD 800", "headphone"), preset(3, "Night listening", ""))

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }
    private fun ImageComposeScene.all(label: String) = nodes().filter { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }

    private var time = 0L
    private fun ImageComposeScene.settle() { repeat(20) { render(time); time += 50_000_000L } }
    private fun ImageComposeScene.click(label: String) {
        all(label).first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    private fun screen(mode: SmMode, material: SmMaterial, report: ImportReport? = null, width: Int = 1280, block: ImageComposeScene.() -> Unit) {
        val vm = SharedPresetsViewModel(
            engine, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            SharedPresetsUi(library = list, items = list, selectedPreset = list.first(), importReport = report),
        )
        val scene = ImageComposeScene(width, 800, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                CompositionLocalProvider(LocalPlatformServices provides inMemoryPlatformServices()) {
                    SmBackdrop(Modifier.fillMaxSize(), blur = false) { SharedPresetsScreen(vm) }
                }
            }
        }
        try {
            scene.settle()
            scene.block()
        } finally { scene.close() }
    }

    private fun ImageComposeScene.save(name: String) =
        File(out, "$name.png").writeBytes(render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test fun theLibraryControlsShowInEveryLook() {
        for (material in SmMaterial.entries) for (mode in SmMode.entries) for (width in listOf(1280, 1000)) {
            screen(mode, material, width = width) {
                for (label in listOf("Import presets", "Export library", "All", "IEMs", "Headphones", "Export…", "Copy APO")) {
                    assertTrue(all(label).isNotEmpty(), "$label is shown, $mode $material $width")
                }
                assertTrue(nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("Online presets from AutoEQ") } == true }, "credits")
                save("presets-$width-$mode-$material")
            }
        }
    }

    @Test fun theMenusOfferWhatTheAndroidAppDoes() {
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            screen(mode, material) {
                click("Export…")
                for (label in listOf("Equalizer APO", "AutoEQ", "Wavelet (GraphicEQ)")) assertTrue(all(label).isNotEmpty(), label)
                save("presets-export-menu-$mode-$material")
            }
            screen(mode, material) {
                click("Export library")
                for (label in listOf("Whole library", "Favourites only")) assertTrue(all(label).isNotEmpty(), label)
                save("presets-library-menu-$mode-$material")
            }
            screen(mode, material, ImportReport("Imported 2 presets; 1 already in My Library.", listOf("preset 3 skipped: a preset needs a name"))) {
                assertTrue(all("preset 3 skipped: a preset needs a name").isNotEmpty())
                save("presets-import-report-$mode-$material")
            }
        }
    }
}
