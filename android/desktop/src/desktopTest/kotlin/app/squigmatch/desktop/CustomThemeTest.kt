package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.SidecarDeviceClient
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.presets.SharedPresetsViewModel
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.theme.ThemeController
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeStore
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile

/** The user's own colour themes on the desktop: chosen, kept over a restart, edited from the settings window. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class CustomThemeTest {
    @TempDir lateinit var dir: File
    private val out = File("../../.design/overhaul/theme").apply { mkdirs() }
    private val mine = ThemeSpec("Mine", "#D22D2D", variant = "colourful")

    private fun settingsOnDisk() = SettingsRepository(DesktopSettingsFiles(File(dir, "settings.json")).open(SettingsRepository.PREFS))
    private fun themesOnDisk(settings: SettingsRepository) = ThemeController(ThemeStore(File(dir, "themes.json")), settings, "ocean")

    @Test fun aCustomThemeSurvivesARestart() {
        ThemeStore(File(dir, "themes.json")).save(listOf(mine))
        val first = settingsOnDisk()
        val chosen = themesOnDisk(first).state.value.custom.single()
        first.update { it.withAppearance(Appearance.fromProperties().copy(spec = chosen)) }

        val again = settingsOnDisk()
        assertEquals("custom:Mine", again.settings.value.themeId, "its own id, not Ocean")
        val found = themeFor(startThemeId(again.settings.value), themesOnDisk(again).state.value)
        assertEquals("#D22D2D", found.spec.seed)
        assertNull(found.missing)
    }

    @Test fun aMissingThemeIsOceanAndSaysSoAndTheChoiceIsKept() {
        val settings = settingsOnDisk()
        settings.update { it.copy(themeId = "custom:Gone", themeChosen = true) }
        val found = themeFor(startThemeId(settings.settings.value), themesOnDisk(settings).state.value)
        assertEquals("ocean", found.spec.id)
        assertEquals("Your theme \"Gone\" couldn't be found, so Ocean is shown.", found.missing)
        settings.update { it.withLook(SmMode.Light, SmMaterial.Flat) }   // changing the mode must not turn the choice into Ocean
        assertEquals("custom:Gone", settings.settings.value.themeId)
        assertEquals("light", settings.settings.value.theme)
    }

    // ---- through the window

    private val bridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String =
            if (fn == "apo_desk_status") """{"found":false}""" else "{}"
    }

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }
    private fun ImageComposeScene.all(label: String) = nodes().filter { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private var time = 0L
    private fun ImageComposeScene.settle() { repeat(24) { render(time); time += 50_000_000L } }
    private fun ImageComposeScene.click(label: String) {
        val node = all(label).last { it.config.getOrNull(SemanticsActions.OnClick) != null }
        node.config[SemanticsActions.OnClick].action!!.invoke(); settle()
    }
    private fun ImageComposeScene.type(from: String, to: String) {
        val field = nodes().single { it.config.getOrNull(SemanticsActions.SetText) != null && it.config.getOrNull(SemanticsProperties.EditableText)?.text == from }
        field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(to)); settle()
    }
    private fun ImageComposeScene.has(label: String) = all(label).isNotEmpty()
    private fun ImageComposeScene.save(name: String) =
        File(out, "$name.png").writeBytes(render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    /** The window's left strip: the title bar and the screen outside the dialogs. */
    private fun ImageComposeScene.strip(): List<Int> {
        val b = Bitmap.makeFromImage(render(time))
        return (0 until 260 step 4).flatMap { x -> (0 until 900 step 4).map { y -> b.getColor(x, y) } }
    }

    private fun window(
        settings: SettingsRepository, themes: ThemeController, settingsOpen: Boolean = true, tab: Int = 5,
        appearance: Appearance = Appearance(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat),
        backupHome: File? = null,
        block: ImageComposeScene.() -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = Engine(bridge)
        val services = inMemoryPlatformServices()
        val s2 = services.settings.appSettings()
        fun vm(kind: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, s2)
        val iem = vm("iem"); val hp = vm("headphone")
        val devices = SharedDeviceViewModel(engine, SidecarDeviceClient(engine), scope, Dispatchers.Unconfined)
        val presets = SharedPresetsViewModel(engine, scope, Dispatchers.Unconfined)
        val scene = ImageComposeScene(1440, 900, Density(1f)) {
            MatchApp(
                iem, hp, engine, services, appearance, initialTab = tab, deviceViewModel = devices, presetsViewModel = presets,
                initialSettingsOpen = settingsOpen, settings = settings, themes = themes, backupHome = backupHome,
            )
        }
        try {
            scene.settle()
            scene.block()
        } finally { scene.close(); scope.cancel() }
    }

    private fun fresh(vararg themes: ThemeSpec, chosen: String? = null): Pair<SettingsRepository, ThemeController> {
        ThemeStore(File(dir, "themes.json")).save(themes.toList())
        val settings = inMemoryPlatformServices().settings.appSettings()
        if (chosen != null) settings.update { it.copy(themeId = chosen, themeChosen = true) }
        return settings to ThemeController(ThemeStore(File(dir, "themes.json")), settings, "ocean")
    }

    @Test fun settingsConfirmsAndCanCancelARestore() {
        val (settings, themes) = fresh()
        val copy = File(dir, "backups/9.2.0").apply { mkdirs() }
        File(copy, "settings.json").writeText("{}")
        val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(copy.lastModified()))
        window(settings, themes, backupHome = dir) {
            click("Restore backup…")
            click("9.2.0  ·  $date")
            assertFalse(pendingRestore(dir))
            click("Restore on next launch")
            assertTrue(pendingRestore(dir))
            click("Close settings")
            click("Settings")
            click("Cancel restore")
            assertFalse(pendingRestore(dir))
        }
    }

    @Test fun theGalleryShowsOwnThemesAndPickingOneSavesItsId() {
        val (settings, themes) = fresh(mine)
        window(settings, themes) {
            assertTrue(has("New theme…") && has("Edit…") && has("Duplicate") && has("Delete"))
            click("Mine")
            assertEquals("custom:Mine", settings.settings.value.themeId)
        }
    }

    @Test fun cancelPutsTheOldLookBack() {
        val (settings, themes) = fresh()
        window(settings, themes) {
            click("Close settings")
            val before = strip()
            click("Settings")
            click("New theme…")
            val editing = strip()
            var changed = false
            repeat(6) { click("Randomise"); if (strip() != editing) changed = true }
            assertTrue(changed, "the window behind the editor shows what is being edited")
            click("Cancel")
            click("Close settings")
            assertEquals(before, strip())
            assertEquals("default", settings.settings.value.themeId, "nothing was saved")
            assertTrue(themes.state.value.custom.isEmpty())
        }
    }

    @Test fun aNewThemeIsSavedAndChosenUnderItsOwnName() {
        val (settings, themes) = fresh()
        window(settings, themes) {
            click("New theme…")
            click("Use this theme"); click("Save")
            assertEquals("custom:My theme", settings.settings.value.themeId)
            assertEquals(listOf("My theme"), themes.state.value.custom.map { it.name })
            assertTrue(has("Settings & Appearance"), "back in the settings window")
        }
    }

    @Test fun duplicatingMakesACopyAndUsesIt() {
        val (settings, themes) = fresh(mine, chosen = "custom:Mine")
        window(settings, themes) {
            click("Duplicate")
            assertEquals("custom:Mine copy", settings.settings.value.themeId)
            assertEquals(listOf("Mine", "Mine copy"), themes.state.value.custom.map { it.name })
        }
    }

    @Test fun deletingTheThemeInUseGoesToOcean() {
        val (settings, themes) = fresh(mine, chosen = "custom:Mine")
        window(settings, themes, appearance = Appearance(mine, SmMode.Dark, SmMaterial.Flat)) {
            click("Delete")
            assertTrue(has("Delete the theme Mine? This can't be undone."))
            click("Delete theme")
            assertEquals("ocean", settings.settings.value.themeId)
            assertTrue(themes.state.value.custom.isEmpty())
        }
    }

    @Test fun aPresetCannotBeDeleted() {
        val (settings, themes) = fresh(mine, chosen = "forest")
        window(settings, themes) {
            val delete = all("Delete").first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertNotEquals(null, delete.config.getOrNull(SemanticsProperties.Disabled))
        }
    }

    @Test fun aMissingThemeIsToldInTheSettingsWindow() {
        val (settings, themes) = fresh(chosen = "custom:Gone")
        window(settings, themes) {
            assertTrue(has("Your theme \"Gone\" couldn't be found, so Ocean is shown."))
            click("Light")
            assertEquals("custom:Gone", settings.settings.value.themeId)
            save("settings-missing-theme")
        }
    }

    @Test fun aMissingThemeIsAlsoToldAtStartUp() {
        val (settings, themes) = fresh(chosen = "custom:Gone")
        window(settings, themes, settingsOpen = false, tab = 0) {
            assertTrue(has("Your theme \"Gone\" couldn't be found, so Ocean is shown."))
            save("startup-missing-theme")
        }
    }

    @Test fun renamingTheThemeInUseKeepsItChosen() {
        val (settings, themes) = fresh(mine, chosen = "custom:Mine")
        window(settings, themes, appearance = Appearance(mine, SmMode.Dark, SmMaterial.Flat)) {
            click("Edit…")
            click("Rename")
            val field = nodes().single { it.config.getOrNull(SemanticsActions.SetText) != null && it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Mine" }
            field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Yours")); settle()
            all("Rename").last { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke(); settle()
            assertEquals("custom:Yours", settings.settings.value.themeId)
            click("Cancel")
            assertTrue(has("Yours"))
        }
    }

    @Test fun atTheThemeLimitDuplicateIsOffAndSaysWhy() {
        val (settings, themes) = fresh(*Array(ThemeStore.MAX_THEMES) { ThemeSpec("T$it", "#D22D2D") }, chosen = "custom:T0")
        window(settings, themes) {
            val duplicate = all("Duplicate").first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertNotEquals(null, duplicate.config.getOrNull(SemanticsProperties.Disabled))
            assertTrue(has("That is the most themes SquigMatch keeps. Delete one first."))
        }
    }

    @Test fun savingTheThemeInUseWithOtherCapitalsKeepsItChosen() {
        val (settings, themes) = fresh(mine, chosen = "custom:Mine")
        window(settings, themes, appearance = Appearance(mine, SmMode.Dark, SmMaterial.Flat)) {
            click("Edit…")
            click("Save as…")
            type("Mine", "mine")
            click("Save")
            click("Cancel")
            assertEquals("custom:mine", settings.settings.value.themeId)
            assertTrue(!has("Your theme \"Mine\" couldn't be found, so Ocean is shown."))
        }
    }

    private val kept = listOf(ThemeSpec("My theme", "#111111"), ThemeSpec("Ocean copy", "#222222"))

    /** A themes.json that another program holds while the app starts; [release] lets go of it. */
    private fun locked(block: (SettingsRepository, ThemeController, release: () -> Unit) -> Unit) {
        val file = File(dir, "themes.json")
        ThemeStore(file).save(kept)
        val settings = inMemoryPlatformServices().settings.appSettings()
        RandomAccessFile(file, "rw").use { held ->
            val lock = held.channel.lock()
            val themes = themesAt(file, settings)
            assertTrue(themes.state.value.custom.isEmpty(), "the lock keeps the file from being read")
            block(settings, themes) { if (lock.isValid) { lock.release(); held.close() } }   // an open handle would stop a save too
        }
    }
    private fun themesAt(file: File, settings: SettingsRepository) = ThemeController(ThemeStore(file), settings, "ocean")
    private fun savedSeeds() = ThemeStore(File(dir, "themes.json")).load().themes.associate { it.name to it.seed }

    @Test fun duplicatingAfterALockedStartDoesNotReplaceATheme() = locked { settings, themes, release ->
        window(settings, themes) {
            release()
            click("Duplicate")
            assertEquals("#222222", savedSeeds()["Ocean copy"])
            assertEquals("#111111", savedSeeds()["My theme"])
            assertEquals("custom:Ocean copy 2", settings.settings.value.themeId)
        }
    }

    @Test fun aNewThemeAfterALockedStartWarnsBeforeItReplacesOne() = locked { settings, themes, release ->
        window(settings, themes) {
            click("New theme…")
            click("Use this theme")
            release()
            click("Save")
            assertEquals("#111111", savedSeeds()["My theme"], "nothing replaced without a warning")
            assertTrue(has("This replaces your theme of that name."))
            assertEquals("default", settings.settings.value.themeId)
            click("Save")
            assertEquals("custom:My theme", settings.settings.value.themeId)
        }
    }

    @Test fun openingSettingsReadsAThemesFileThatWasLocked() = locked { settings, themes, release ->
        window(settings, themes, settingsOpen = false, tab = 0) {
            release()
            click("Settings")
            assertTrue(has("My theme") && has("Ocean copy"))
        }
    }

    @Test fun aDamagedThemesFileIsToldBesideTheMissingTheme() {
        File(dir, "themes.json").writeText("not json")
        val settings = inMemoryPlatformServices().settings.appSettings()
        settings.update { it.copy(themeId = "custom:Mine", themeChosen = true) }
        val both = "Your saved themes could not be read, so they were reset. Your theme \"Mine\" couldn't be found, so Ocean is shown."
        val themes = themesAt(File(dir, "themes.json"), settings)
        window(settings, themes, settingsOpen = false, tab = 0) {
            assertTrue(has(both), "at start-up")
            save("startup-damaged-and-missing")
            click("Settings")
            assertTrue(has(both), "in Settings")
            save("settings-damaged-and-missing")
        }
    }

    @Test fun aClickBesideTheEditorKeepsTheUnsavedTheme() {
        val (settings, themes) = fresh()
        window(settings, themes) {
            click("New theme…")
            sendPointerEvent(PointerEventType.Press, Offset(150f, 500f)); settle()
            sendPointerEvent(PointerEventType.Release, Offset(150f, 500f)); settle()
            assertTrue(has("Randomise"), "the editor is still open")
        }
    }

    @Test fun picturesOfTheGalleryInEveryLook() {
        val (settings, themes) = fresh(mine, ThemeSpec("A rather long theme name of forty letters", "#2DD26F"), chosen = "custom:Mine")
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            window(settings, themes, appearance = Appearance(themes.state.value.custom.last(), mode, material)) { save("settings-$mode-$material") }
        }
    }
}
