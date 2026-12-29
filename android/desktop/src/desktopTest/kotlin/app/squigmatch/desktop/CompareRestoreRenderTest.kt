package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.compare.LAST_SET_NAME
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.ui.SharedCompareScreen
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The notice Compare shows when the saved comparison could not be brought back. */
class CompareRestoreRenderTest {
    private val ocean = Appearance.spec("ocean")

    /** A saved comparison whose first load fails. */
    private class Offline : EngineBridge {
        var loads = 0
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "load_index" -> """{"count":1}"""
            "cmp_get", "cmp_render" -> "{}"
            "cmp_sets_list" -> """[{"id":"last","name":"$LAST_SET_NAME","curves":2}]"""
            "cmp_sets_load" -> { if (++loads == 1) throw Engine.EngineError("offline"); """{"notes":[],"state":{}}""" }
            else -> "[]"
        }
    }

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }

    private fun show(mode: SmMode, material: SmMaterial, wide: Boolean, press: String) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = Offline()
        val vm = SharedCompareViewModel(Engine(engine), scope, Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val scene = ImageComposeScene(if (wide) 1100 else 360, 800, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, mode, material, density = if (wide) SmDensity.Desktop else SmDensity.Phone, fonts = DesktopFonts) {
                    SharedCompareScreen(vm, onUseInMatch = { _, _ -> }, onSettings = {}, layout = if (wide) MatchLayout.Wide else MatchLayout.Narrow)
                }
            }
        }
        var t = 0L
        fun settle() = repeat(10) { scene.render(t); t += 50_000_000L }
        fun nodes(label: String) = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }.filter { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        try {
            settle()
            val name = "restore-${if (wide) "wide" else "phone"}-${mode.name.lowercase()}-${material.name.lowercase()}"
            for (label in listOf("Try again", "Start a new comparison")) assertTrue(nodes(label).isNotEmpty(), "$name shows $label")
            val out = File("../../.design/overhaul/compare").apply { mkdirs() }
            File(out, "$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            vm.openSet("other")          // asks before it replaces the comparison that could not be restored
            settle()
            assertTrue(nodes("Replace your last comparison?").isNotEmpty(), "$name asks")
            vm.cancelSetsConfirm()
            settle()
            assertEquals(1, engine.loads)
            nodes(press).first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!()
            settle()
            assertFalse(vm.ui.value.unrestored)
            assertTrue(nodes("Start a new comparison").isEmpty(), "$name: the notice goes")
            assertEquals(if (press == "Try again") 2 else 1, engine.loads)
        } finally { scene.close(); scope.cancel() }
    }

    @Test fun theNoticeAndItsTwoChoicesInEveryLook() {
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) for (material in listOf(SmMaterial.Flat, SmMaterial.Glass)) {
            show(mode, material, wide = true, press = "Try again")
            show(mode, material, wide = false, press = "Start a new comparison")
        }
    }
}
