package app.squigmatch.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.Role
import org.jetbrains.skia.Bitmap
import org.junit.jupiter.api.Assertions.assertNotEquals
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.theme.ThemeController
import app.squigmatch.shared.ui.theme.ThemeEditorDialog
import app.squigmatch.shared.ui.theme.ThemeRandom
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeStore
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The shared theme editor, as the desktop panel and as the phone page. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class ThemeEditorRenderTest {
    @TempDir lateinit var dir: File
    private val out = File("../../.design/overhaul/theme").apply { mkdirs() }

    private val previews = mutableListOf<ThemeSpec>()
    private val used = mutableListOf<String>()
    private var closed = 0

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }
    private fun ImageComposeScene.all(label: String) = nodes().filter { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun ImageComposeScene.button(label: String) = all(label).first { it.config.getOrNull(SemanticsActions.OnClick) != null }
    private fun SemanticsNode.enabled() = config.getOrNull(SemanticsProperties.Disabled) == null

    private var time = 0L
    private fun ImageComposeScene.settle() { repeat(20) { render(time); time += 50_000_000L } }
    private fun ImageComposeScene.click(label: String) { button(label).config[SemanticsActions.OnClick].action!!.invoke(); settle() }

    private fun editor(
        mode: SmMode = SmMode.Dark, material: SmMaterial = SmMaterial.Glass, fullScreen: Boolean = false, showModeFields: Boolean = false,
        startNew: Boolean = false, currentId: String = "ocean", check: ((ThemeSpec) -> List<String>)? = null,
        block: ImageComposeScene.(ThemeController) -> Unit,
    ) {
        val settings = inMemoryPlatformServices().settings.appSettings()
        val controller = ThemeController(ThemeStore(File(dir, "themes.json")), settings, "ocean")
        val (width, height) = if (fullScreen) 412 to 900 else 1200 to 820
        val s = ImageComposeScene(width, height, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), mode, material, if (fullScreen) SmDensity.Phone else SmDensity.Desktop, DesktopFonts) {
                SmBackdrop(Modifier.fillMaxSize(), blur = false) {
                    if (check == null) {
                        ThemeEditorDialog(controller.state.value, controller, currentId, showModeFields, { used += it }, { closed++ }, fullScreen, startNew, { previews += it })
                    } else {
                        ThemeEditorDialog(controller.state.value, controller, currentId, showModeFields, { used += it }, { closed++ }, fullScreen, startNew, { previews += it }, check)
                    }
                }
            }
        }
        try {
            s.settle()
            s.block(controller)
        } finally { s.close() }
    }

    private fun ImageComposeScene.save(name: String) =
        File(out, "$name.png").writeBytes(render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test fun theDesktopEditorLeavesOutTheTwoModeFields() {
        editor {
            assertTrue(all("Style").isNotEmpty() && all("Contrast").isNotEmpty())
            assertTrue(all("Light or dark").isEmpty(), "the app's own Mode picks this")
            assertTrue(all("True black").isEmpty())
        }
        editor(fullScreen = true, showModeFields = true) {
            assertTrue(all("Light or dark").isNotEmpty())
            assertTrue(all("True black").isNotEmpty())
        }
    }

    @Test fun randomisePicksAnotherWheelColourAndShowsIt() = editor {
        val before = previews.last()
        click("Randomise")
        val after = previews.last()
        assertTrue(after.seed in ThemeRandom.SEEDS && after.seed != before.seed, "${before.seed} -> ${after.seed}")
    }

    @Test fun aThemeThatDoesNotReadCannotBeSavedOrUsed() = editor(check = { listOf("Flat Light", "Glass Light") }) {
        assertTrue(all("This can't be saved: its text would be hard to read in Flat Light, Glass Light.").isNotEmpty())
        for (label in listOf("Save as…", "Duplicate", "Use this theme")) assertTrue(!button(label).enabled(), "$label is off")
        assertTrue(button("Cancel").enabled())
    }

    @Test fun usingAPresetClosesThePanel() = editor {
        click("Use this theme")
        assertEquals(listOf("ocean"), used)
        assertEquals(1, closed)
    }

    @Test fun aNewThemeHasAFreeNameAndAsksForOneBeforeUse() {
        ThemeStore(File(dir, "themes.json")).save(listOf(ThemeSpec("My theme", "#D22D2D")))
        editor(startNew = true) { c ->
            click("Use this theme")
            assertTrue(all("Save theme as").isNotEmpty())
            assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "My theme 2" }, "the suggested name is free")
            click("Save")
            assertEquals(listOf("My theme", "My theme 2"), c.state.value.custom.map { it.name })
            assertEquals(listOf("custom:My theme 2"), used, "one click both saves and uses")
            assertEquals(1, closed)
        }
    }

    private fun ImageComposeScene.pixel(x: Int, y: Int) = Bitmap.makeFromImage(render(time)).getColor(x, y)

    @Test fun theColourCirclesHaveNamesAndAFocusRing() = editor {
        val circle = button("Primary colour: Violet")
        assertEquals(Role.RadioButton, circle.config.getOrNull(SemanticsProperties.Role))
        assertEquals(false, circle.config.getOrNull(SemanticsProperties.Selected))
        val at = circle.boundsInWindow
        val x = at.left.toInt() - 2
        val y = at.center.y.toInt()
        val before = pixel(x, y)
        circle.config[SemanticsActions.RequestFocus].action!!.invoke(); settle()
        save("editor-swatch-focus")
        assertNotEquals(before, pixel(x, y), "a ring round the focused circle")
        click("Primary colour: Violet")
        assertEquals(true, button("Primary colour: Violet").config.getOrNull(SemanticsProperties.Selected))
    }

    /** The colour of the preview card headed "Dark", just left of that word. */
    private fun ImageComposeScene.darkCard(): Int {
        nodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
        settle()
        val word = all("Dark").last().boundsInWindow
        return pixel(word.left.toInt() - 5, word.center.y.toInt())
    }

    @Test fun theDarkPreviewShowsTrueBlackOnlyWhereItCanBeChosen() {
        val black = 0xFF000000.toInt()
        editor { click("High contrast"); assertNotEquals(black, darkCard(), "the desktop ignores True black") }
        editor(fullScreen = true, showModeFields = true) { click("High contrast"); assertEquals(black, darkCard()) }
    }

    @Test fun aClickBesideThePanelDoesNotCloseIt() = editor {
        sendPointerEvent(PointerEventType.Press, Offset(50f, 400f)); settle()
        sendPointerEvent(PointerEventType.Release, Offset(50f, 400f)); settle()
        assertEquals(0, closed)
    }

    @Test fun picturesOfTheEditorInEveryLook() {
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            editor(mode, material) { save("editor-panel-$mode-$material") }
            editor(mode, material, fullScreen = true, showModeFields = true) { save("editor-phone-$mode-$material") }
        }
        editor(startNew = true, check = { listOf("Flat Light") }) {
            nodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
            settle(); save("editor-panel-warning")
        }
    }
}
