package app.squigmatch.desktop

import androidx.compose.ui.input.pointer.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpRender
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.SimilarBase
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.SimilarRow
import app.squigmatch.shared.compare.ui.SharedCompareScreen
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedBytes
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SaveResult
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class DesktopCompareRenderTest {
    private val ocean = Appearance.spec("ocean")

    private fun fakeCompareBridge(long: Boolean = false, empty: Boolean = false, calls: MutableList<Pair<String, List<Any?>>> = mutableListOf()): EngineBridge {
        val n = 128
        val freqs = List(n) { i -> (20.0 * Math.pow(1000.0, i / (n - 1.0))).toFloat() }
        fun curve(phase: Double, amp: Double) = List(n) { i -> (amp * sin(i / 14.0 + phase)).toFloat() }
        val first = if (long) "Thieaudio Monarch MkIV Anniversary Edition" else "Moondrop Blessing 2"
        val second = if (long) "Tanchjim Oxygen Special Collaboration Edition" else "Tanchjim Oxygen"
        val state = if (empty) CmpState() else CmpState(
            curves = listOf(
                CmpCurve("c1", label = first, model = first, colour = "#5AA9FF", reviewer = "Adri-N", rig = "711"),
                CmpCurve("c2", label = second, model = second, colour = "#FFA857", reviewer = "Aftersound", rig = "711"),
            ),
            references = listOf(
                CmpCurve("r1", kind = "target", label = "Harman IE 2019", colour = "#8A8F98", reviewer = "Harman", rig = "711"),
            ),
            count = 2,
            cap = 10,
            palette = listOf("#5AA9FF", "#FFA857", "#6FD49A", "#FF7A7A", "#C792EA"),
            tiltRanges = mapOf(
                "tilt_db_oct" to listOf(-4.0, 4.0),
                "bass_db" to listOf(-15.0, 15.0),
                "treble_db" to listOf(-15.0, 15.0),
                "ear_db" to listOf(-10.0, 10.0),
            ),
        )
        val render = if (empty) CmpRender() else CmpRender(
            freqs = freqs,
            series = listOf(
                CmpSeries("c1", first, "#5AA9FF", db = curve(0.0, 4.0).map { it }),
                CmpSeries("c2", second, "#FFA857", db = curve(0.3, 3.6).map { it }),
                CmpSeries("r1", "Harman IE 2019", "#8A8F98", dashed = true, reference = true, db = curve(0.1, 3.2).map { it }),
            ),
            yRange = listOf(-10f, 10f),
            yCenter = 0f,
        )
        val sim = SimilarResult(
            freqs = freqs,
            base = SimilarBase(first, "Adri-N", "711", curve(0.0, 4.0)),
            rangeKey = "10k",
            rigPolicy = "same",
            trebleHalf = true,
            checked = 75,
            similar = listOf(
                SimilarRow(101, second, "Aftersound", "711", 0, 0.85, curve(0.15, 3.9), curve(1.1, 1.4), 8, 0.17),
                SimilarRow(102, "Moondrop Kato", "Animagus", "711", 0, 1.00, curve(0.25, 3.7), curve(1.6, 1.8), 8, 0.21),
                SimilarRow(103, "Tripowin Olina", "Aftersound", "711", 0, 1.03, curve(0.4, 4.2), curve(0.8, 2.0), 8, 0.15),
                SimilarRow(104, "Hidition Viento B", "Elise Audio", "711", 0, 1.04, curve(0.55, 3.5), curve(2.1, 1.5), 8, 0.28),
                SimilarRow(105, "Moondrop Starfield", "Acho Reviews", "711", 0, 1.08, curve(0.7, 4.4), curve(1.4, 2.2), 8, 0.16),
                SimilarRow(106, "Truthear Hexa", "Adri-N", "711", 0, 1.12, curve(0.9, 3.3), List(n) { (1.8 * cos(it / 10.0)).toFloat() }, 8, 0.18),
                SimilarRow(107, "Softears RSV", "Animagus", "711", 0, 1.15, curve(1.0, 3.3), curve(0.2, 1.2), 8, 0.24),
                SimilarRow(108, "7Hz Timeless", "Acho Reviews", "711", 0, 1.19, curve(1.1, 3.3), curve(0.5, 1.2), 8, 0.20),
            ),
        )
        return object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = also { calls += fn to args }.let { when (fn) {
                "load_index" -> """{"count":100}"""
                "cmp_get" -> EngineJson.json.encodeToString(CmpState.serializer(), state)
                "cmp_render" -> EngineJson.json.encodeToString(CmpRender.serializer(), render)
                "cmp_sets_list" -> "[]"
                "find_similar" -> EngineJson.json.encodeToString(SimilarResult.serializer(), sim)
                "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                "cmp_set" -> EngineJson.json.encodeToString(CmpState.serializer(), state)
                "cmp_share" -> """{"code":"sm2:abc","squig_link":"https://example.squig.link/?share=A,B"}"""
                else -> EngineJson.json.encodeToString(app.squigmatch.shared.EngineState.serializer(), fittedState(connected = null))
            } }
        }
    }

    @Test fun theCompareTabRendersWithFindSimilarInDarkGlassLightFlatAndPhone() {
        val out = File("../../.design/overhaul/phase4").apply { mkdirs() }
        val jobs = listOf(
            Triple("desktop-compare-dark-glass", SmMode.Dark, SmMaterial.Glass),
            Triple("desktop-compare-light-flat", SmMode.Light, SmMaterial.Flat),
        )
        for ((name, mode, mat) in jobs) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val bridge = fakeCompareBridge()
            val engine = Engine(bridge)
            val services = inMemoryPlatformServices()
            val settings = services.settings.appSettings()
            val iem = MatchViewModel(engine, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, settings)
            val hp = MatchViewModel(engine, scope, Dispatchers.Unconfined, "headphone", ReplayPolicy.None, services, settings)
            val cmp = SharedCompareViewModel(engine, scope, Dispatchers.Unconfined)
            cmp.ensureStarted()
            cmp.findSimilar()
            val scene = ImageComposeScene(1440, 900, Density(1f)) {
                MatchApp(iem, hp, engine, services, Appearance(ocean, mode, mat), initialTab = 2, compareViewModel = cmp)
            }
            try {
                var t = 0L
                repeat(15) { scene.render(t); t += 50_000_000L }
                val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(out, "$name.png").writeBytes(png)
                val bmp = Bitmap.makeFromImage(Image.makeFromEncoded(png))
                assertEquals(1440, bmp.width); assertEquals(900, bmp.height)
                val colours = HashSet<Int>()
                for (x in 0 until 1440 step 8) for (y in 0 until 900 step 8) colours += bmp.getColor(x, y)
                assertTrue(colours.size > 100, "$name drew ${colours.size} colours")
            } finally { scene.close(); scope.cancel() }
        }

        // Phone Compare, tall enough for the lower EQ graph, at both phone widths (pictures to look at)
        for (width in listOf(360, 412)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val engine = Engine(fakeCompareBridge())
            val services = inMemoryPlatformServices()
            val cmp = SharedCompareViewModel(engine, scope, Dispatchers.Unconfined)
            cmp.ensureStarted()
            cmp.findSimilar()
            val tall = ImageComposeScene(width, 1300, Density(1f)) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(ocean, SmMode.Light, SmMaterial.Flat, density = SmDensity.Phone, fonts = DesktopFonts) {
                        SharedCompareScreen(cmp, onUseInMatch = { _, _ -> }, onSettings = {}, layout = MatchLayout.Narrow)
                    }
                }
            }
            try {
                repeat(15) { tall.render(it * 50_000_000L) }
                File(out, "phone-compare-$width-light.png").writeBytes(tall.render(1_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            } finally { tall.close(); scope.cancel() }
        }

        // Phone Compare render
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = Engine(fakeCompareBridge())
        val services = inMemoryPlatformServices()
        val cmp = SharedCompareViewModel(engine, scope, Dispatchers.Unconfined)
        cmp.ensureStarted()
        cmp.findSimilar()
        val phoneScene = ImageComposeScene(390, 844, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, density = SmDensity.Phone, fonts = DesktopFonts) {
                    SharedCompareScreen(cmp, onUseInMatch = { _, _ -> }, onSettings = {}, layout = MatchLayout.Narrow)
                }
            }
        }
        try {
            var t = 0L
            repeat(15) { phoneScene.render(t); t += 50_000_000L }
            val png = phoneScene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "phone-compare-dark-glass.png").writeBytes(png)
            assertEquals(390, Bitmap.makeFromImage(Image.makeFromEncoded(png)).width)
        } finally { phoneScene.close(); scope.cancel() }
    }

    // ---- the screen at every width the layout must hold, and what its controls do

    private class Saver(var result: SaveResult = SaveResult.Saved) : FilePicker {
        var name = ""
        var bytes = ByteArray(0)
        /** While set, saving waits on it, as a save dialog does. */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> = OpenResult.Cancelled
        override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = OpenResult.Cancelled
        override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult = result
        override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult {
            name = suggestedName
            this.bytes = bytes
            gate?.await()
            return result
        }
    }

    private inner class Screen(
        width: Int, height: Int, wide: Boolean, long: Boolean = false, empty: Boolean = false, search: Boolean = true,
        mode: SmMode = SmMode.Dark, material: SmMaterial = SmMaterial.Flat,
    ) : AutoCloseable {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val used = mutableListOf<Pair<String, String>>()
        val stacked = mutableListOf<Pair<List<String>, String>>()
        val saver = Saver()
        private val base = inMemoryPlatformServices()
        val services = PlatformServices(base.settings, saver, base.clipboard, base.sharer, base.urls)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = SharedCompareViewModel(Engine(fakeCompareBridge(long, empty, calls)), scope, Dispatchers.Unconfined).also {
            it.ensureStarted()
            if (search && !empty) it.findSimilar()
        }
        private val scene = ImageComposeScene(width, height, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, mode, material, density = if (wide) SmDensity.Desktop else SmDensity.Phone, fonts = DesktopFonts) {
                    SharedCompareScreen(vm, onStack = { ids, side -> stacked += ids to side }, onUseInMatch = { id, side -> used += id to side }, onSettings = {}, layout = if (wide) MatchLayout.Wide else MatchLayout.Narrow)
                }
            }
        }
        private var t = 0L
        fun settle(frames: Int = 15) = repeat(frames) { scene.render(t); t += 50_000_000L }
        init { settle() }
        private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
        fun nodes(label: String) = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }.filter { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun has(label: String) = nodes(label).isNotEmpty()
        fun enabled(label: String) = SemanticsProperties.Disabled !in nodes(label).first().config
        fun press(label: String, ctrl: Boolean = false, shift: Boolean = false, right: Boolean = false) {
            // The first curve also appears in the Find similar selector. Click the row in the left pane.
            val pos = nodes(label).map { it.boundsInRoot }.filter { it.width > 0f && it.height > 0f }
                .minBy { it.left }.center
            scene.sendPointerEvent(PointerEventType.Move, pos, type = PointerType.Mouse, buttons = PointerButtons())
            val button = if (right) PointerButton.Secondary else PointerButton.Primary
            scene.sendPointerEvent(PointerEventType.Press, pos, type = PointerType.Mouse, button = button,
                buttons = PointerButtons(isPrimaryPressed = !right, isSecondaryPressed = right),
                keyboardModifiers = PointerKeyboardModifiers(isCtrlPressed = ctrl, isShiftPressed = shift))
            scene.sendPointerEvent(PointerEventType.Release, pos, type = PointerType.Mouse, button = button, buttons = PointerButtons())
            settle()
        }
        fun click(label: String) {
            val node = nodes(label).firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }
                ?: error("\"$label\" cannot be clicked")
            node.config[SemanticsActions.OnClick].action!!()
            settle()
        }
        /** Waits (real time) for what runs off the UI thread. */
        fun await(done: () -> Boolean) { var i = 0; while (!done() && i++ < 200) { settle(1); Thread.sleep(20) }; assertTrue(done()) }
        fun shoot(name: String) {
            val out = File("../../.design/overhaul/compare").apply { mkdirs() }
            File(out, "$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        override fun close() { scene.close(); scope.cancel() }
    }

    @Test fun modifiedClicksStackInOrderAndRightClickOpensActions() {
        Screen(1440, 900, true, search = false).use { screen ->
            screen.press("Moondrop Blessing 2", ctrl = true)
            assertTrue(screen.has("Clear selection"), "Curve locations: " + screen.nodes("Moondrop Blessing 2").map { it.boundsInRoot })
            screen.press("Tanchjim Oxygen", shift = true)
            screen.click("Stack to source")
            assertEquals(listOf(listOf("c1", "c2") to "source"), screen.stacked)
            screen.press("Tanchjim Oxygen", right = true)
            assertTrue(screen.has("Use as source"))
            screen.vm.onEngineRestart()
            screen.settle()
            assertFalse(screen.has("Clear selection"))
            assertFalse(screen.has("Use as source"))
        }
    }

    @Test fun thePagesAsPicturesAtEveryWidth() {
        for ((w, h) in listOf(1100 to 800, 1440 to 850, 1920 to 1030)) {
            Screen(w, h, wide = true, long = w != 1440).use { it.shoot("wide-$w-results") }
        }
        Screen(1100, 800, wide = true, search = false).use { it.shoot("wide-1100-no-result") }
        Screen(1440, 850, wide = true, empty = true).use { it.shoot("wide-1440-empty") }
        Screen(1440, 850, wide = true, mode = SmMode.Light, material = SmMaterial.Glass).use { it.shoot("wide-1440-light-glass") }
        for (w in listOf(360, 412)) {
            Screen(w, 800, wide = false, long = w == 360).use { it.shoot("phone-$w-first") }
            Screen(w, 2600, wide = false, long = w == 360, mode = SmMode.Black).use { it.shoot("phone-$w-whole") }
            Screen(w, 800, wide = false, search = false).use { it.shoot("phone-$w-no-result") }
            Screen(w, 800, wide = false, empty = true, mode = SmMode.Light).use { it.shoot("phone-$w-empty") }
        }
    }

    @Test fun theGraphControlsStayWithResultsAndBackToCompareKeepsThem() {
        Screen(1440, 850, wide = true).use { s ->
            for (control in listOf("Loudness", "Off", "Avg", "Baseline", "Back to Compare")) assertTrue(s.has(control), "$control is above the results")
            s.click("1/6")
            assertTrue(s.calls.any { it.first == "cmp_set" && "smoothing_oct" in it.second.first().toString() })
            s.click("Baseline")
            assertTrue(s.calls.any { it.first == "cmp_set" && it.second.first().toString() == "{\"baseline_id\":\"c1\"}" }, "the switch sets the base as the baseline")
            s.click("Back to Compare")
            assertNotNull(s.vm.ui.value.similarResult, "the results are kept")
            assertTrue(!s.vm.ui.value.similarOverlay)
            assertTrue(s.has("Loudness") && s.has("Moondrop Kato"), "controls and the ranked list are still there")
            s.click("Show matches")
            assertTrue(s.vm.ui.value.similarOverlay)
        }
    }

    @Test fun everyRankedRowCanBeUsedOrAddedAndTheBaseCanBeChanged() {
        Screen(1440, 850, wide = true).use { s ->
            assertTrue(s.has("Use Softears RSV as target"), "eight rows fit, ticked or not")
            s.click("Add Moondrop Kato to graph")
            assertTrue(s.calls.any { it.first == "cmp_add" })
            s.click("Change base")
            assertTrue(s.has("Browse for another\u2026"))
        }
    }

    @Test fun matchAToBLoadsBothCurvesOnThePhoneAndSaysWhyWhenItCannot() {
        Screen(412, 800, wide = false).use { s ->
            s.click("Match A \u2192 B")
            assertEquals(listOf("c1" to "source", "c2" to "target"), s.used)
        }
        Screen(360, 800, wide = false, empty = true).use { s ->
            assertTrue(s.has("Add two curves to match them"))
            assertTrue(!s.enabled("Match A \u2192 B"))
        }
    }

    @Test fun exportPngDrawsAPictureTwiceTheSizeAndSaysWhenItCannotBeSaved() {
        Screen(1440, 850, wide = true, long = true).use { s ->
            s.click("Export PNG")
            s.await { s.vm.ui.value.message != null }
            assertEquals("SquigMatch comparison.png", s.saver.name)
            val image = Image.makeFromEncoded(s.saver.bytes)
            assertEquals(2400, image.width)
            assertTrue(image.height > 1400)
            val out = File("../../.design/overhaul/compare").apply { mkdirs() }
            File(out, "export.png").writeBytes(s.saver.bytes)
            s.vm.messageShown()
            s.saver.result = SaveResult.Failed("The disk is full.")
            s.click("Export PNG")
            s.await { s.vm.ui.value.message != null }
            assertEquals("Could not save the picture: The disk is full.", s.vm.ui.value.message)
        }
    }

    @Test fun whileThePictureIsBeingSavedTheButtonSaysSoAndTakesNoSecondClick() {
        Screen(1440, 850, wide = true).use { s ->
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            s.saver.gate = gate
            s.click("Export PNG")
            s.await { s.saver.bytes.isNotEmpty() }
            assertTrue(s.has("Saving\u2026"))
            assertTrue(!s.enabled("Export PNG"))
            gate.complete(Unit)
            s.await { s.vm.ui.value.message != null }
            s.settle()
            assertTrue(s.has("PNG") && s.enabled("Export PNG"))
        }
    }

    @Test fun clearResultsDropsTheRankedListAndKeepsTheCurves() {
        for ((w, h, wide) in listOf(Triple(1440, 850, true), Triple(412, 2600, false))) Screen(w, h, wide = wide).use { s ->
            val curves = s.vm.ui.value.count
            s.shoot("clear-results-$w")
            s.click("Clear results")
            assertEquals(null, s.vm.ui.value.similarResult)
            assertTrue(!s.has("Clear results") && !s.has("Show matches"))
            assertEquals(curves, s.vm.ui.value.count)
            assertTrue(s.calls.none { it.first == "cmp_clear" })
        }
    }

    @Test fun squigLinkIsCopiedFromTheBar() {
        Screen(1440, 850, wide = true).use { s ->
            s.click("squig.link")
            s.await { s.vm.ui.value.message == "squig.link copied." }
            assertEquals("https://example.squig.link/?share=A,B", s.services.clipboard.readText())
        }
    }

}
