package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The EQ editor's undo keys and its two whole-EQ buttons, in the desktop window. */
@OptIn(InternalComposeUiApi::class)
class EditorKeysTest {
    internal class Window(
        private val respond: (String, List<Any?>) -> String = { _, _ -> "{}" },
        initialTab: Int = 3,
    ) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = respond(fn, args)
        })
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        private fun vm(k: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, k, ReplayPolicy.None, services, settings)
        val eq = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined).also {
            it.loadDocument(EqDocument(-6.0, listOf(EqBandDto("PK", 100.0, 6.0, 1.0, true), EqBandDto("PK", 3000.0, -4.0, 2.0, true))), "Mine")
        }
        val iem = vm("iem")
        private val hp = vm("headphone")
        val scene = ImageComposeScene(1440, 900, Density(1f)) { MatchApp(iem, hp, engine, services, Appearance.fromProperties(), initialTab = initialTab, eqEditorViewModel = eq) }
        private var t = 0L

        fun settle(frames: Int = 12) { repeat(frames) { scene.render(t); t += 50_000_000L } }
        private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence { yield(this@walk); children.forEach { yieldAll(it.walk()) } }
        fun labelled(label: String): SemanticsNode? = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }.firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }
        fun texts(text: String) = nodes().count { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }
        fun type(label: String, text: String) {
            val field = nodes().first { SemanticsActions.SetText in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)); settle()
        }
        fun typed(label: String): String = nodes().first { SemanticsActions.SetText in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            .config[SemanticsProperties.EditableText].text
        fun slide(label: String, value: Float) {
            val slider = nodes().first { SemanticsActions.SetProgress in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            slider.config[SemanticsActions.SetProgress].action!!.invoke(value); settle()
        }
        /** Asks each tooltip on the page to show, as a long press does, until one shows [text]. */
        fun tooltipShows(text: String): Boolean {
            val before = texts(text)
            return nodes().filter { SemanticsActions.OnLongClick in it.config }.any {
                it.config[SemanticsActions.OnLongClick].action!!.invoke(); settle(3)
                texts(text) > before
            }
        }
        private fun node(label: String) = labelled(label) ?: error("no \"$label\" on the page")
        fun click(label: String) { node(label).config[SemanticsActions.OnClick].action!!.invoke(); settle() }
        /** Puts the keyboard in the first text field on the page (the preamp). */
        fun focusField() {
            val field = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }.first { SemanticsActions.SetText in it.config }
            field.config[SemanticsActions.RequestFocus].action!!.invoke(); settle()
        }
        fun ctrl(key: Key, shift: Boolean = false) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = true, isShiftPressed = shift)); settle()
        }
        fun rightClick(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary); settle()
            scene.sendPointerEvent(PointerEventType.Release, at, buttons = PointerButtons(), button = PointerButton.Secondary); settle()
        }
        fun rightClick(label: String, fromLeft: Float? = null) = node(label).boundsInRoot.let { rightClick(if (fromLeft == null) it.center else Offset(it.left + fromLeft, it.center.y)) }
        val bands get() = eq.ui.value.eq.bands.size
        override fun close() { scene.close(); scope.cancel() }
    }

    @Test fun clearAsksFirstAndTheUndoKeysWork() = Window().use { w ->
        w.settle()
        w.click("Clear all bands")
        assertEquals(2, w.bands, "asked first")
        w.click("Cancel")
        assertEquals(2, w.bands)
        w.click("Clear all bands")
        w.click("Clear all")
        assertEquals(0, w.bands)
        w.ctrl(Key.Z)
        assertEquals(2, w.bands)
        w.ctrl(Key.Y)
        assertEquals(0, w.bands)
        w.ctrl(Key.Z)
        w.ctrl(Key.Z, shift = true)
        assertEquals(0, w.bands)
        w.ctrl(Key.Z)
        w.click("Zero all gains")
        assertEquals(listOf(0.0, 0.0), w.eq.ui.value.eq.bands.map { it.gain })
        w.ctrl(Key.Z)
        assertEquals(listOf(6.0, -4.0), w.eq.ui.value.eq.bands.map { it.gain })
    }

    @Test fun aRightClickOnABandOffersItsActionsAndEachCanBeUndone() = Window().use { w ->
        w.settle()
        val first = w.eq.ui.value.eq.bands
        fun undone() { w.ctrl(Key.Z); assertEquals(first, w.eq.ui.value.eq.bands) }

        w.rightClick("+6.0")   // the first band's fader
        w.click("Low shelf")
        assertEquals("LSC", w.eq.ui.value.eq.bands[0].type); undone()
        w.rightClick("-4.0")
        w.click("Turn off")
        assertEquals(listOf(true, false), w.eq.ui.value.eq.bands.map { it.enabled }); undone()
        w.rightClick("-4.0")
        w.click("Duplicate")
        assertEquals(3, w.bands); undone()
        w.rightClick(Offset(533f, 291f))   // the first band's ball on the graph (100 Hz, +6 dB)
        w.click("Delete")
        assertEquals(listOf(3000.0), w.eq.ui.value.eq.bands.map { it.fc }); undone()
        w.click("Table")
        w.rightClick("2", fromLeft = 18f)   // the second row's number
        w.click("High shelf")
        assertEquals("HSC", w.eq.ui.value.eq.bands[1].type); undone()
    }

    @Test fun theColourEditorOpensFromItsButtonAndCanBeCancelled() = Window().use { w ->
        w.settle()
        w.click("Edit colours\u2026")
        assertEquals(true, w.labelled("Change colour 1") != null)
        w.click("Add colour")
        w.click("Cancel")
        assertEquals(null, w.labelled("Add colour"))
    }

    @Test fun aFocusedTextFieldKeepsItsOwnUndo() = Window().use { w ->
        w.settle()
        w.click("Zero all gains")
        w.focusField()
        w.ctrl(Key.Z)
        w.ctrl(Key.Z, shift = true)
        w.ctrl(Key.Y)
        assertEquals(listOf(0.0, 0.0), w.eq.ui.value.eq.bands.map { it.gain })
        assertEquals(true, w.eq.ui.value.canUndo)
        // Enter leaves the field, and the keys are the editor's again
        w.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)); w.settle()
        w.ctrl(Key.Z)
        assertEquals(listOf(6.0, -4.0), w.eq.ui.value.eq.bands.map { it.gain })
    }
}
