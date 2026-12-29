package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Test
import java.io.File

/** The editor's newer controls in Dark, Black and Light, each Flat and Glass. */
class DesktopEditorExtrasRenderTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })

    private val RIGHT_CLICK_A_FADER = "right-click a fader"

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence { yield(this@walk); children.forEach { yieldAll(it.walk()) } }

    private fun render(name: String, mode: SmMode, material: SmMaterial, steps: List<String> = emptyList()) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        val iem = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
        val hp = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
        val eq = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined)
        eq.applyPreset(EqShapes.library().presets.first { it.id == "club" })
        eq.consumeMessage()
        val scene = ImageComposeScene(1440, 900, Density(1f)) {
            MatchApp(iem, hp, engine, services, Appearance(Appearance.spec("ocean"), mode, material), initialTab = 3, eqEditorViewModel = eq)
        }
        try {
            var t = 0L
            fun settle() = repeat(12) { scene.render(t); t += 50_000_000L }
            settle()
            for (step in steps) {
                if (step == RIGHT_CLICK_A_FADER) {
                    val at = Offset(600f, 800f)
                    scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary); settle()
                    scene.sendPointerEvent(PointerEventType.Release, at, buttons = PointerButtons(), button = PointerButton.Secondary); settle()
                    continue
                }
                val node = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }.first { n ->
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == step } == true ||
                        n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(step) == true
                }
                node.config[SemanticsActions.OnClick].action!!.invoke(); settle()
            }
            val out = File("../../.design/overhaul/phase6").apply { mkdirs() }
            File(out, "$name-${mode.name}-${material.name}.png".lowercase()).writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally { scene.close(); scope.cancel() }
    }

    private fun everywhere(name: String, steps: List<String>) {
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) for (material in listOf(SmMaterial.Flat, SmMaterial.Glass)) {
            render(name, mode, material, steps)
        }
    }

    @Test fun theWholeEqButtonsAndTheirQuestionRender() {
        everywhere("editor-buttons", emptyList())
        everywhere("editor-clear", listOf("Clear all bands"))
    }

    @Test fun theColourEditorRenders() = everywhere("editor-colours", listOf("Edit colours\u2026"))

    @Test fun theBandMenuRenders() = everywhere("editor-menu", listOf(RIGHT_CLICK_A_FADER))
}
