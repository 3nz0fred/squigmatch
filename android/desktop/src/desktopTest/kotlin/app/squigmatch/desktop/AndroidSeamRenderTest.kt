package app.squigmatch.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Earbuds
import androidx.compose.material.icons.rounded.StackedLineChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmBottomBar
import app.squigmatch.shared.ui.components.SmNavItem
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import app.squigmatch.shared.ui.tokens.SmTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The Android phone shell at 390 x 844: the REAL shared Match screen over a canned engine with the app's bottom bar (the shared
 * [SmBottomBar] the Android app composes), and the seam with the tabs that are still Material: Material composables (the same kinds
 * Compare, Settings and Device use) drawn under the Material scheme the app now builds, the old scheme bridged onto the Sm tokens
 * ([SmTokens.bridge]). The Android :app itself cannot be rendered here (it is androidx, not Compose Multiplatform), so the Material
 * pages are stand-ins built from the same Material parts; they show what the bridge does to those parts, not those screens' layout.
 * The pictures go to .design/overhaul/phase3/android-*.png (git-ignored).
 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class AndroidSeamRenderTest {
    private val ocean = galleryThemes().first { it.id == "ocean" }
    private val looks = listOf(Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("light-flat", SmMode.Light, SmMaterial.Flat), Triple("black", SmMode.Black, SmMaterial.Flat))
    private val tabs = listOf(
        SmNavItem("Match", "Match", Icons.Rounded.Earbuds), SmNavItem("Compare", "Compare", Icons.Rounded.StackedLineChart), SmNavItem("Editor", "Editor", Icons.Rounded.Tune),
        SmNavItem("Device", "Device", Icons.Rounded.Usb), SmNavItem("Presets", "Presets", Icons.Rounded.LibraryMusic),
    )

    /** What the Android app's Material theme used before the bridge: a stock scheme that knows nothing of the Sm tokens. */
    private fun oldScheme(mode: SmMode): ColorScheme = if (mode == SmMode.Light) lightColorScheme() else darkColorScheme()

    private fun render(mode: SmMode, material: SmMaterial, content: @Composable () -> Unit): ByteArray {
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            SmTheme(ocean, mode, material, density = SmDensity.Phone, fonts = DesktopFonts) { content() }
        }
        try {
            var t = 0L
            repeat(30) { scene.render(t); t += 50_000_000L }
            return scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
        } finally { scene.close() }
    }

    private fun out() = File("../../.design/overhaul/phase3").apply { mkdirs() }

    private fun matchWithBar(mode: SmMode, material: SmMaterial): ByteArray {
        val json = EngineJson.json.encodeToString(EngineState.serializer(), fittedState())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        fun vm(kind: String) = MatchViewModel(Engine(CannedBridge(json)), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, settings)
        val iem = vm("iem"); val hp = vm("headphone")
        iem.start()
        try {
            return render(mode, material) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmBackdrop(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) { MatchScreen(iem, hp, "iem", {}, onSettings = {}) }
                            SmBottomBar(tabs, "Match", {})
                        }
                    }
                }
            }
        } finally { scope.cancel() }
    }

    /** A Material page of the kind Compare / Settings use: cards, list rows, switch, buttons, chips, a snackbar. [bridged] false is how it looked before. */
    @Composable private fun MaterialTab(mode: SmMode, material: SmMaterial, bridged: Boolean, selected: String, body: @Composable () -> Unit) {
        val tokens = LocalSmTokens.current
        val scheme = if (bridged) tokens.bridge(oldScheme(mode)) else oldScheme(mode)
        MaterialTheme(colorScheme = scheme) {
            SmBackdrop(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        Surface(Modifier.fillMaxSize(), color = if (material == SmMaterial.Glass) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background) {
                            Column(Modifier.fillMaxSize().padding(top = 24.dp)) { body() }
                        }
                    }
                    SmBottomBar(tabs, selected, {})
                }
            }
        }
    }

    @Composable private fun SeamPage(material: SmMaterial) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Compare", style = MaterialTheme.typography.headlineSmall)
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                    Text("Curves", style = MaterialTheme.typography.titleMedium)
                    Text("Moondrop Blessing 2 against Thieaudio Monarch MkIV", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(true, {}, { Text("Same rig") }); FilterChip(false, {}, { Text("Full range") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({}) { Text("Add curve") }; FilledTonalButton({}) { Text("Find similar") }
                    }
                }
            }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                ListItem(headlineContent = { Text("Match levels") }, supportingContent = { Text("Line the curves up at 1 kHz") }, trailingContent = { Switch(true, {}) })
                HorizontalDivider()
                ListItem(headlineContent = { Text("Show the target") }, supportingContent = { Text("Dashed, behind the curves") }, trailingContent = { Switch(false, {}) })
            }
            Snackbar(Modifier.fillMaxWidth()) { Text("Added Blessing 2 to Compare.") }
        }
    }

    /** The Device tab's write and backup area, as Material parts: the slot card, the diagnostic row with Restore backup, the result boxes. */
    @Composable private fun BackupPage() {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Device", style = MaterialTheme.typography.headlineSmall)
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                    Text("FiiO KA15", style = MaterialTheme.typography.titleMedium)
                    Text("10 bands, 12 dB, Q 0.1 to 10, shelves", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), androidx.compose.ui.Alignment.CenterVertically) {
                        TextButton({}) { Text("Undo: Slot 1") }
                        OutlinedButton({}) { Text("Restore backup", maxLines = 1) }
                        Icon(Icons.Rounded.MoreVert, "More diagnostics")
                    }
                }
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text("Written and read back: every band matches. The slot was backed up first.", Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                Text("The read-back differs in band 7 (0.1 dB).", Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text("Slot 2: Custom, 10 bands", Modifier.padding(14.dp))
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Text("Slot 3: empty", Modifier.padding(10.dp), color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
    }

    private fun check(name: String, png: ByteArray) {
        File(out(), name).writeBytes(png)
        val bmp = Bitmap.makeFromImage(Image.makeFromEncoded(png))
        assertEquals(390, bmp.width); assertEquals(844, bmp.height)
        val colours = HashSet<Int>()
        for (x in 0 until 390 step 5) for (y in 0 until 844 step 5) colours += bmp.getColor(x, y)
        assertTrue(colours.size > 12, "$name drew something: ${colours.size} colours")
    }

    @Test fun theMatchTabWithTheBottomBarRendersInDarkGlassLightFlatAndBlack() {
        for ((name, mode, material) in looks) check("android-match-bar-$name.png", matchWithBar(mode, material))
    }

    @Test fun anotherTabTakesTheSameColoursThroughTheBridge() {
        for ((name, mode, material) in looks) {
            val after = render(mode, material) { MaterialTab(mode, material, true, "Compare") { SeamPage(material) } }
            check("android-seam-compare-$name.png", after)
            val before = render(mode, material) { MaterialTab(mode, material, false, "Compare") { SeamPage(material) } }
            check("android-seam-compare-$name-before.png", before)
            assertTrue(!after.contentEquals(before), "the bridge changes the Material page in $name")
        }
    }

    @Test fun theSaveAndBackupPageTakesTheThemeThroughTheBridge() {
        for ((name, mode, material) in looks) {
            val after = render(mode, material) { MaterialTab(mode, material, true, "Device") { BackupPage() } }
            check("android-backup-$name.png", after)
            val before = render(mode, material) { MaterialTab(mode, material, false, "Device") { BackupPage() } }
            check("android-backup-$name-before.png", before)
        }
    }

    @Test fun theBridgeGivesTheMaterialRolesTheTokens() {
        for ((_, mode, material) in looks) {
            val t = SmTokens.of(ocean, mode, material)
            val s = t.bridge(oldScheme(mode))
            assertEquals(t.bg, s.background)
            // the text colours are the tokens', pushed a little toward the ink only where Glass needs it for the lighter panes
            if (material == SmMaterial.Flat) { assertEquals(t.tx, s.onSurface); assertEquals(t.tx2, s.onSurfaceVariant) }
            assertEquals(t.s1, s.surfaceContainer); assertEquals(t.s2, s.surfaceContainerHigh); assertEquals(t.s1, s.surface)
            assertTrue(listOf(s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest).all { it != s.background }, "every card role shows on the window colour")
            assertEquals(t.acs, s.secondaryContainer); assertEquals(t.line2, s.outlineVariant)
            assertEquals(t.tx, s.inverseSurface, "the snackbar is a true inverse"); assertEquals(t.bg, s.inverseOnSurface)
            assertNotEquals(oldScheme(mode).surfaceContainerHigh, s.surfaceContainerHigh)
        }
    }

    @Test fun theBottomBarHasFiveTabsOneSelectedAndAPhoneSizedHitAreaEach() {
        val picked = mutableListOf<String>()
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, density = SmDensity.Phone, fonts = DesktopFonts) {
                Box(Modifier.fillMaxSize()) { Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) { SmBottomBar(tabs, "Compare", { picked += it }) } }
            }
        }
        try {
            repeat(5) { scene.render(it * 50_000_000L) }
            fun walk(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }
            val all = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
            val tabNodes = all.filter { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Tab }
            assertEquals(listOf("Match", "Compare", "Editor", "Device", "Presets"), tabNodes.map { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)!!.first().text })
            assertEquals(listOf(false, true, false, false, false), tabNodes.map { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Selected) })
            assertTrue(tabNodes.all { it.size.height >= 48 && it.size.width >= 48 }, "each tab is at least 48 dp: ${tabNodes.map { it.size }}")
            tabNodes[3].config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)!!.action!!.invoke()
            assertEquals(listOf("Device"), picked)
        } finally { scene.close() }
    }
}
