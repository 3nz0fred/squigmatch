package app.squigmatch.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.desktop.chrome.ChromeRegions
import app.squigmatch.desktop.chrome.ChromeTabs
import app.squigmatch.desktop.chrome.MIN_WINDOW_WIDTH_DP
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.about.AboutDto
import app.squigmatch.shared.about.AboutUi
import app.squigmatch.shared.about.AboutViewModel
import app.squigmatch.shared.about.UpdateCheckDto
import app.squigmatch.shared.about.UpdateProgressDto
import app.squigmatch.shared.about.ui.AboutSection
import app.squigmatch.shared.device.CatalogueStatusDto
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** About in the settings window, and the update notice in the title bar. Pictures: .design/overhaul/about. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class DesktopAboutRenderTest {
    private val out = File("../../.design/overhaul/about").apply { mkdirs() }

    /** Answers from memory: nothing here reaches a network. */
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = when (fn) {
            "about_info" -> """{"version":"9.2.0-beta.5","licence":"MIT","repo_url":"https://github.com/3nz0fred/squigmatch","notices":"https://github.com/3nz0fred/squigmatch/blob/main/THIRD_PARTY_NOTICES.md"}"""
            "hw_catalogue_status" -> """{"version":12,"source":"downloaded","devices":30,"checked":"2026-12-20T10:00:00Z","error":null,"skipped":[]}"""
            "update_install" -> throw Engine.EngineError("The downloaded update was changed, so it was not started. Download it again.")
            else -> error("unexpected $fn")
        }
    })
    private val found = UpdateCheckDto("9.2.0-beta.5", true, "9.3.0", "https://github.com/3nz0fred/squigmatch/releases/tag/v9.3.0", "SquigMatch 9.3.0 is available.")

    private fun about(update: UpdateCheckDto?, linkError: String? = null, installedIn: String? = null, more: (AboutUi) -> AboutUi = { it }) = AboutViewModel(
        engine, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, inMemoryPlatformServices().settings.appSettings(),
        inMemoryPlatformServices().urls,
        more(AboutUi(
            info = AboutDto("9.2.0-beta.5", "MIT"), update = update, message = update?.message,
            catalogue = CatalogueStatusDto(12, "downloaded", 30, "2026-12-20T10:00:00Z"), linkError = linkError,
        )), installedIn,
    )

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }
    private fun ImageComposeScene.all(label: String) = nodes().filter { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }

    private fun settings(mode: SmMode, material: SmMaterial, vm: AboutViewModel, toEnd: Boolean = true, block: ImageComposeScene.() -> Unit) {
        val scene = ImageComposeScene(900, 820, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                SmBackdrop(Modifier.fillMaxSize(), blur = false) {
                    DesktopSettingsDialog(
                        appearance = Appearance(Appearance.spec("ocean"), mode, material), onAppearanceChange = {},
                        abSource = "pink_noise", abLoudnessMatch = true,
                        onAbSourceChange = {}, onAbLoudnessChange = {}, apoSection = {},
                        onDismiss = {}, onThemeChosen = {}, about = { AboutSection(vm) },
                    )
                }
            }
        }
        var time = 0L
        fun settle() = repeat(20) { scene.render(time); time += 50_000_000L }
        try {
            settle()
            if (toEnd) scene.nodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
            if (toEnd) settle()
            scene.block()
        } finally { scene.close() }
    }

    private fun ImageComposeScene.save(name: String) =
        File(out, "$name.png").writeBytes(render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test fun aboutShowsEverythingInEveryLook() {
        for (material in SmMaterial.entries) for (mode in SmMode.entries) {
            settings(mode, material, about(found)) {
                for (label in listOf("About & updates", "SquigMatch 9.2.0-beta.5 · MIT licence", "Check for updates on start", "Check now",
                    "Open release page", "SquigMatch 9.3.0 is available.", "Check for new devices", "Third-party notices", "GitHub project page")) {
                    assertTrue(all(label).isNotEmpty(), "$label is shown, $mode $material")
                }
                assertEquals(1, all("Supported devices: list v12 · downloaded 2026-12-20").size)
                save("about-$mode-$material")
            }
        }
        settings(SmMode.Dark, SmMaterial.Glass, about(null)) {
            assertTrue(all("Open release page").isEmpty(), "nothing found, nothing to open")
        }
    }

    @Test fun anInstalledCopyDownloadsAndThenRestarts() {
        val steps = listOf<Triple<String, (AboutUi) -> AboutUi, List<String>>>(
            Triple("found", { it }, listOf("Download 9.3.0", "What's new")),
            Triple("downloading", { it.copy(downloading = UpdateProgressDto(45_000_000, 124_000_000)) }, listOf("Downloading: 45 of 124 MB", "Cancel the download")),
            Triple("ready", { it.copy(ready = "9.3.0") }, listOf("Restart and update", "SquigMatch closes, installs 9.3.0 and opens again.")),
            Triple("failed", { it.copy(updateError = "The release's file list is not signed by SquigMatch.") }, listOf("Download 9.3.0", "The release's file list is not signed by SquigMatch.")),
        )
        for ((name, change, labels) in steps) for ((mode, material) in listOf(SmMode.Dark to SmMaterial.Glass, SmMode.Light to SmMaterial.Flat)) {
            settings(mode, material, about(found, installedIn = "C:/apps", more = change)) {
                for (label in labels) assertEquals(1, all(label).size, "$label, $name $mode")
                assertTrue(all("Open release page").isEmpty())
                save("update-$name-$mode-$material")
            }
        }
    }

    @Test fun theUpdateIsInSightWhenTheTitleBarAsksForIt() {
        settings(SmMode.Dark, SmMaterial.Flat, about(found, installedIn = "C:/apps") { it.copy(reveal = true) }, toEnd = false) {
            val node = all("Download 9.3.0").first()
            assertTrue(node.boundsInRoot.height >= node.size.height && node.size.height > 0, "${node.boundsInRoot}")
        }
    }

    @Test fun aRefusalIsInSightAlsoWhenSettingsIsAlreadyOpenAtTheUpdate() {
        val vm = about(found, installedIn = "C:/apps") { it.copy(ready = "9.3.0", reveal = true) }
        settings(SmMode.Dark, SmMaterial.Flat, vm, toEnd = false) {
            vm.install()
            for (i in 0 until 20) render(1_000_000_000L + i * 50_000_000L)
            save("update-refused")
            val node = all("The downloaded update was changed, so it was not started. Download it again.").single()
            assertTrue(node.boundsInRoot.height >= node.size.height && node.size.height > 0, "${node.boundsInRoot}")
        }
    }

    @Test fun aPageThatWouldNotOpenIsInSightWhenSettingsOpens() {
        val said = "Couldn't open the page. SquigMatch is at github.com/3nz0fred/squigmatch."
        settings(SmMode.Dark, SmMaterial.Flat, about(found, said), toEnd = false) {
            val node = all(said).single()
            assertTrue(node.boundsInRoot.height >= node.size.height && node.size.height > 0, "all of it is on screen: ${node.boundsInRoot}")
        }
    }

    private fun bar(width: Int, update: String?, device: String?, mode: SmMode = SmMode.Dark, material: SmMaterial = SmMaterial.Flat, block: ImageComposeScene.(ChromeRegions) -> Unit) {
        val regions = ChromeRegions()
        val scene = ImageComposeScene(width, 46, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                TitleBar("Ready", true, null, deviceName = device, onDevice = {}, onSearch = {}, onSettings = {}, regions = regions, update = update)
            }
        }
        try {
            repeat(6) { scene.render(it * 50_000_000L) }
            scene.block(regions)
        } finally { scene.close() }
    }

    @Test fun theTitleBarTellsOfAnUpdateOnlyWhenThereIsOne() {
        bar(1440, null, null) { regions ->
            assertTrue(all("Update available").isEmpty())
            assertEquals(ChromeTabs.size + 5, regions.clients().size)
        }
        for (width in listOf(1920, 1440, MIN_WINDOW_WIDTH_DP)) bar(width, "9.3.0", "FiiO Q15 Portable Desktop-class DAC Amp!") { regions ->
            assertEquals(1, all("SquigMatch 9.3.0 is available").size, "named at width=$width")
            assertEquals(ChromeTabs.size + 6, regions.clients().size, "and pressable, not a place to drag by")
            val minimise = all("Minimize").single().positionInRoot.x
            assertTrue(regions.clients().filter { it.left < minimise }.all { it.right <= minimise }, "nothing reaches the window buttons")
        }
    }

    @Test fun theNoticeGivesUpItsWordsBeforeTheTabsDo() {
        bar(MIN_WINDOW_WIDTH_DP, "9.3.0", null) { assertTrue(all("Update available").isEmpty()) }
        bar(1920, "9.3.0", null) { assertEquals(1, all("Update available").size) }
    }

    @Test fun picturesOfTheTitleBarNotice() {
        for (material in SmMaterial.entries) for (mode in SmMode.entries) for (width in listOf(1440, MIN_WINDOW_WIDTH_DP)) {
            bar(width, "9.3.0", "FiiO KA15", mode, material) {
                File(out, "titlebar-$width-$mode-$material.png").writeBytes(render(400_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
    }
}
