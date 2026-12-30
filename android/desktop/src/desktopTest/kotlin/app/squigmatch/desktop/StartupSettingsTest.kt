package app.squigmatch.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.settings.ui.ProfilesSection
import app.squigmatch.shared.settings.ui.StartupDefaultsSection
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Start-up defaults and profiles in the PC's settings window. Pictures: .design/overhaul/startup. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class StartupSettingsTest {
    private val out = File("../../.design/overhaul/startup").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val sent = CopyOnWriteArrayList<List<Any?>>()
    private var failing = false
    private var copied: String? = "null"
    @Volatile private var asked = 0
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "state", "set_settings" -> {
                if (fn == "set_settings") { sent += args; if (failing) error("engine said no") }
                """{"index_count":3,"noun_plural":"IEMs","devices":["KA15","Generic","AutoEq"],"connected":"KA15","settings":{"n_bands":8,"device":"KA15","wish":{"n_bands":14}}}"""
            }
            "qt_import_message" -> { asked++; copied ?: error("the engine did not start") }
            "apo_desk_status" -> """{"found":true,"config_dir":"C:\\apo","default_file":"","outputs":[]}"""
            else -> "{}"
        }
    })
    private val services = inMemoryPlatformServices()
    private val repo = services.settings.appSettings()
    private fun vm(kind: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, repo)
    private val iem = vm("iem")
    private val headphones = vm("headphone")
    private var scene: ImageComposeScene? = null
    private var time = 0L

    @AfterEach fun close() { scene?.close(); scope.cancel() }

    private fun settle(frames: Int = 12) = repeat(frames) { scene!!.render(time); time += 50_000_000L }
    private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
    private fun nodes() = scene!!.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
    private fun all(label: String) = nodes().filter { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun press(label: String) {
        val n = all(label).last { it.config.getOrNull(SemanticsActions.OnClick) != null }
        assertFalse(n.config.contains(SemanticsProperties.Disabled), "$label can be pressed")
        n.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }
    private fun enabled(label: String) = all(label).any { it.config.getOrNull(SemanticsActions.OnClick) != null && !it.config.contains(SemanticsProperties.Disabled) }
    private fun field(label: String) = nodes().last { it.config.getOrNull(SemanticsActions.SetText) != null && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
    /** The field in the settings window, not the one on the page behind it. */
    private fun dialogNodes() = scene!!.semanticsOwners.map { walk(it.rootSemanticsNode) }
        .last { list -> list.any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Start-up defaults" } == true } }
    private fun bandsField() = dialogNodes()
        .single { it.config.getOrNull(SemanticsActions.SetText) != null }
    private fun type(n: SemanticsNode, text: String) {
        n.config[SemanticsActions.RequestFocus].action!!.invoke(); settle(3)
        n.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)); settle(3)
    }
    private fun save(name: String) = File(out, "$name.png").writeBytes(scene!!.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    private fun window(kind: String = "iem", mode: SmMode = SmMode.Dark, material: SmMaterial = SmMaterial.Flat, start: Boolean = true) {
        if (start) (if (kind == "headphone") headphones else iem).start()
        scene?.close()
        time = 0L
        scene = ImageComposeScene(1280, 1000, Density(1f)) {
            MatchApp(iem, headphones, engine, services, Appearance(Appearance.spec("ocean"), mode, material), initialKind = kind, initialSettingsOpen = true)
        }
        settle()
    }

    private fun startSaying(message: String?, importing: Boolean = true) {
        iem.start()
        scene = ImageComposeScene(1280, 1000, Density(1f)) {
            MatchApp(iem, headphones, engine, services, Appearance(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat), startMessage = message, importing = importing)
        }
        repeat(20) { settle(2); Thread.sleep(15) }      // the engine is asked on another thread
    }

    @Test fun whatTheEngineCopiedIsAddedToTheStartMessage() {
        copied = "\"Also copied: 2 presets.\""
        startSaying("Copied: your look.")
        assertEquals(1, asked)
        assertTrue(all("Copied: your look. Also copied: 2 presets.").isNotEmpty())
    }

    @Test fun theStartMessageStaysWhenTheEngineCopiedNothingOrFailed() {
        for (answer in listOf("null", null)) {
            copied = answer
            startSaying("Copied: your look.")
            assertTrue(all("Copied: your look.").isNotEmpty(), "$answer")
            scene!!.close(); scene = null; time = 0L
        }
    }

    @Test fun withoutAnImportTheEngineIsNotAsked() {
        startSaying(null, importing = false)
        assertEquals(0, asked)
    }

    @Test fun bothSectionsShowInEveryLook() {
        repo.update { it.copy(defaults = Defaults(bands = 13), profiles = listOf(Profile(1, "Night", bands = 14, device = "Generic", maxOut = true), Profile(2, "A profile with a name that takes up all forty", bands = 5))) }
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            window(mode = mode, material = material)
            for (label in listOf("Start-up defaults", "Bands", "Max out", "Shelf filters", "Smooth first", "Add preferences as filters", "Profiles", "Night", "14 bands · Generic · Max out", "Save current…"))
                assertTrue(all(label).isNotEmpty(), "$label, $mode $material")
            dialogNodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 620f)
            settle()
            save("pc-$mode-$material")
        }
    }

    @Test fun anyBandCountShowsAsItIs() {
        repo.update { it.copy(defaults = Defaults(bands = 13)) }
        window()
        assertEquals("13", bandsField().config[SemanticsProperties.EditableText].text)
    }

    /** Not this session's values: the engine starts with its own when nothing was saved. */
    @Test fun unsetDefaultsShowWhatTheAppStartsWith() {
        window()
        assertEquals("10", bandsField().config[SemanticsProperties.EditableText].text)
        assertTrue(all("Device: First in the list").isNotEmpty())
    }

    @Test fun aTypedBandCountIsKeptWhenDoneIsPressed() {
        window()
        type(bandsField(), "13")
        press("Done")
        assertEquals(13, repo.settings.value.defaults.bands)
    }

    @Test fun aDeviceIsChosenAndTakenBack() {
        window()
        press("Device: First in the list")
        press("KA15 (connected)")
        assertEquals("KA15", repo.settings.value.defaults.device)
        press("Device: KA15 (connected)")
        press("First in the list")
        assertNull(repo.settings.value.defaults.device)
    }

    @Test fun aProfileIsSavedRenamedLoadedAndDeleted() {
        window()
        press("Save current…")
        assertFalse(enabled("Save"), "a profile needs a name")
        type(field("Name"), "Night"); press("Save")
        val saved = repo.settings.value.profiles.single()
        assertEquals("Night", saved.name)
        assertEquals(14, saved.bands, "the user's own count, not what the connected device allows")
        assertTrue(all("Saved profile Night.").isNotEmpty(), "said inside the settings window")
        press("Rename Night"); type(field("Name"), "Late"); press("Rename")
        assertEquals("Late", repo.settings.value.profiles.single().name)
        sent.clear()
        press("Load Late")
        assertEquals("iem", sent.single().first())
        assertTrue(all("Loaded Late.").isNotEmpty())
        press("Delete Late"); press("Cancel")
        assertEquals(1, repo.settings.value.profiles.size)
        press("Delete Late"); press("Delete")
        assertTrue(repo.settings.value.profiles.isEmpty())
    }

    /** The Profiles button in Fit settings: the same section, so Delete asks there too. */
    @Test fun theMatchPagesProfilesWindowAsksBeforeDeletingAndClosesOnLoad() {
        repo.update { it.copy(profiles = listOf(Profile(1, "Night"), Profile(2, "Late"))) }
        window()
        press("Done")
        press("Profiles\u2026")
        press("Delete Night")
        assertEquals(2, repo.settings.value.profiles.size)
        press("Delete")
        assertEquals(listOf("Late"), repo.settings.value.profiles.map { it.name })
        save("pc-profiles-window")
        press("Load Late")
        assertTrue(all("Load Late").isEmpty())
        assertTrue(all("Loaded Late.").isNotEmpty())
    }

    @Test fun aProfileThatCouldNotBeLoadedIsSaid() {
        repo.update { it.copy(profiles = listOf(Profile(1, "Night"))) }
        window()
        failing = true
        press("Load Night")
        assertTrue(all("Loaded Night.").isEmpty())
        assertTrue(all("Night wasn't loaded. engine said no").isNotEmpty())
    }

    @Test fun profilesFollowTheHeadphonesTab() {
        repo.update { it.copy(profiles = listOf(Profile(1, "Night"))) }
        window("headphone")
        sent.clear()
        press("Load Night")
        assertEquals("headphone", sent.single().first())
    }

    @Test fun nothingToSaveOrLoadUntilTheEngineIsUp() {
        repo.update { it.copy(profiles = listOf(Profile(1, "Night"))) }
        scene = ImageComposeScene(700, 1200, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat, SmDensity.Desktop, DesktopFonts) {
                val saved by repo.settings.collectAsState()
                ProfilesSection(saved.profiles, iem, onAsk = {})
            }
        }
        settle()
        assertFalse(enabled("Load Night")); assertFalse(enabled("Save current…"))
        assertTrue(enabled("Rename Night"))
    }

    @Test fun picturesOnAPhone() {
        repo.update { it.copy(defaults = Defaults(bands = 13), profiles = listOf(Profile(1, "Night", bands = 14, device = "Generic", maxOut = true))) }
        iem.start()
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            scene?.close(); time = 0L
            scene = ImageComposeScene(360, 1250, Density(1f)) {
                SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Phone, DesktopFonts) {
                    SmBackdrop(Modifier.fillMaxSize(), blur = false) {
                        val saved by repo.settings.collectAsState()
                        Column(Modifier.padding(12.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                            SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) { StartupDefaultsSection(saved.defaults, iem.state, iem) }
                            SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) { ProfilesSection(saved.profiles, iem, onAsk = {}) }
                        }
                    }
                }
            }
            settle()
            val button = all("Save current…").single { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertTrue(button.boundsInRoot.right <= 360f && button.boundsInRoot.bottom <= 1250f, "fits a narrow phone")
            save("phone-$mode-$material")
        }
    }
}
