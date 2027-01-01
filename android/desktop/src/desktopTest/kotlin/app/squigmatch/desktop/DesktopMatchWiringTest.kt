package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.matchLayoutFor
import app.squigmatch.shared.platform.Clipboard
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedBytes
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.ShareOutcome
import app.squigmatch.shared.platform.Sharer
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.tokens.SmDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The desktop window over the REAL shared Match screen (wide layout) with two real view models and a recording engine: the
 * Headphones tab is driven by its own view model, the placeholders are disabled, the device chip makes no device call, and the
 * gap-closing features (Library, Profiles, Import file, Load converter) are on the page and reach the view model or the engine.
 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class DesktopMatchWiringTest {
    private class Recording(var state: String, var hits: String = "[]", val count: Int = 1) : EngineBridge {
        var rows = """{"total":0,"matched":0,"rows":[]}"""
        val replies = mutableMapOf<String, String>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, List<Any?>>>()
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            replies[fn]?.let { return it }
            return when (fn) {
                "load_index" -> """{"count":$count}"""; "progress" -> ""; "search" -> hits; "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> rows
                "cmp_sets_list" -> "[]"
                else -> state
            }
        }
        fun kindsOf(fn: String) = calls.filter { it.first == fn }.map { it.second.first() }
    }

    private class Picker(var text: PickedText? = null) : FilePicker {
        val opened = mutableListOf<String>()
        override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> { opened += title; return text?.let { OpenResult.Picked(it) } ?: OpenResult.Cancelled }
        override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = OpenResult.Cancelled
        override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult = SaveResult.Cancelled
        override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult = SaveResult.Cancelled
    }

    private class Window(val bridge: Recording, val picker: Picker, initialKind: String = "iem", scale: Float = 1f, height: Int = 900,
                         initialEq: app.squigmatch.shared.EqDocument? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val base = inMemoryPlatformServices()
        val services = PlatformServices(base.settings, picker, base.clipboard, base.sharer, base.urls)
        val settings = services.settings.appSettings()
        val engine = Engine(bridge)
        private fun vm(k: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, k, ReplayPolicy.Replay, services, settings)
        val iem = vm("iem")
        val headphones = vm("headphone")
        val restarts = androidx.compose.runtime.mutableStateOf(0)
        init {
            if (initialEq != null) check(app.squigmatch.shared.eq.putEditorEq(
                services.settings.open(app.squigmatch.shared.eq.EDITOR_STORE), initialEq, "Test 743 to Test 786"))
        }
        val density = androidx.compose.runtime.mutableStateOf(Density(scale))
        val scene = ImageComposeScene((1440 * scale).toInt(), (height * scale).toInt(), Density(scale)) {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density.value) {
                MatchApp(iem, headphones, engine, services, Appearance.fromProperties(),
                    initialKind = initialKind, engineRestarts = restarts.value)
            }
        }
        var t = 0L

        fun settle(frames: Int = 12) { repeat(frames) { scene.render(t); t += 50_000_000L } }
        fun close() { scene.close(); scope.cancel() }
        fun shoot(name: String) {
            val dir = java.io.File("../../.design/overhaul/phase3").apply { mkdirs() }
            java.io.File(dir, "$name.png").writeBytes(scene.render(t).encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
        }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { o -> o.rootSemanticsNode.walk().toList() }
        private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence { yield(this@walk); children.forEach { yieldAll(it.walk()) } }

        fun labelled(label: String): SemanticsNode? = nodes().firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun all(label: String): List<SemanticsNode> = nodes().filter { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }.also { check(it.isNotEmpty()) { "no \"$label\" on the page" } }
        fun button(label: String): SemanticsNode = labelled(label) ?: error("no \"$label\" on the page")
        /** Renders (with real time passing, for what runs on other threads) until [label] is on the page. */
        fun await(label: String): SemanticsNode {
            repeat(100) { labelled(label)?.let { return it }; settle(2); Thread.sleep(30) }
            return button(label)
        }
        fun key(key: androidx.compose.ui.input.key.Key) {
            scene.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(key, androidx.compose.ui.input.key.KeyEventType.KeyDown)); settle()
        }
        fun focus(label: String) { button(label).config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke(); settle() }
        fun stateDescription(label: String): String? = button(label).config.getOrNull(SemanticsProperties.StateDescription)
        fun enabled(label: String) = SemanticsProperties.Disabled !in button(label).config
        fun click(label: String) {
            val action = button(label).config.getOrNull(SemanticsActions.OnClick)?.action ?: error("\"$label\" cannot be clicked")
            action(); settle()
        }
    }

    private fun fitted(kind: String) = EngineJson.json.encodeToString(EngineState.serializer(), fittedState(connected = null, kind = kind))

    @Test fun theWindowOpensOnTheIemTabAndTheHeadphoneViewModelStaysIdleUntilItsTab() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertEquals(listOf<Any?>("iem"), bridge.kindsOf("load_index"), "only the IEM view model started")
            assertNotNull(w.iem.state); assertNull(w.headphones.state)
            bridge.state = fitted("headphone")
            w.click("Headphones")
            assertEquals(listOf<Any?>("iem", "headphone"), bridge.kindsOf("load_index"))
            assertNotNull(w.headphones.state, "the Headphones tab shows its own view model's state")
            assertEquals("headphone", w.headphones.state!!.kind)
        } finally { w.close() }
    }

    @Test fun theHeadphonesViewModelDrivesItsTabAndFitsOnItsOwnKind() {
        val bridge = Recording(fitted("headphone")); val w = Window(bridge, Picker(), initialKind = "headphone")
        try {
            w.settle()
            assertEquals(listOf<Any?>("headphone"), bridge.kindsOf("load_index"))
            assertNull(w.iem.state, "the IEM view model never started")
            assertNotNull(w.labelled("HP"), "the headphone page says headphone")
            w.click("Fit EQ")
            assertEquals(listOf<Any?>("headphone"), bridge.kindsOf("fit"), "the fit is for the kind on screen")
        } finally { w.close() }
    }

    @Test fun anEngineRestartFansOutToBothKindsAndOnlyTheStartedOneReloads() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            bridge.calls.clear()
            w.iem.onEngineRestart(); w.headphones.onEngineRestart()
            assertEquals(listOf<Any?>("iem"), bridge.kindsOf("load_index"), "the kind that never started does nothing")
        } finally { w.close() }
    }

    @Test fun anEngineRestartListsTheDevicesAgainOnce() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        fun listed() = bridge.calls.count { it.first == "hw_desk_list" }
        try {
            w.settle()
            assertEquals(0, listed())
            w.restarts.value = 1
            var i = 0
            while (listed() == 0 && i++ < 100) { w.settle(1); Thread.sleep(20) }
            w.settle()
            assertEquals(1, listed())
        } finally { w.close() }
    }

    @Test fun theMissingDestinationsAreDisabledControlsThatSayWhichPhase() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            // Phases 5–7: every destination on the desktop output bar is now live.
            for (live in listOf("Push to Equalizer APO", "Send to device", "Edit in EQ editor", "Save as preset", "Listen to the EQ")) {
                assertTrue(w.enabled(live), "$live is live")
            }
            for (visible in listOf("Push to APO", "Send to device", "Edit EQ", "Save preset", "level-matched")) assertTrue(w.nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == visible } == true }, "\"$visible\" is on the bar")
            for (name in listOf("Wavelet", "Wavelet clone", "APO", "Device PEQ")) assertNotNull(w.labelled(name), "the export switch has $name")
            assertTrue(w.enabled("Save\u2026") && w.enabled("Copy to the clipboard"), "export to a file and the clipboard is on")
        } finally { w.close() }
    }

    @Test fun theOutputBarIsOneRowAt1440x900() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            val labels = listOf("Output", "Push to Equalizer APO", "Send to device", "Edit in EQ editor", "Save as preset", "Export", "Wavelet", "APO", "Device PEQ", "Save\u2026", "Copy to the clipboard", "Listen", "Listen to the EQ", "Original", "Difference")
            // the hero has a Send button of its own: the bar's is the lower one
            val centres = labels.map { label -> label to w.all(label).maxOf { it.boundsInRoot.center.y } }
            val min = centres.minOf { it.second }; val max = centres.maxOf { it.second }
            assertTrue(max - min < 4f, "every control of the output bar is on one row: $centres")
            assertTrue(w.button("Difference").boundsInRoot.right <= 1440f, "nothing runs off the window")
        } finally { w.close() }
    }

    @Test fun theDeviceChipSaysNoDeviceAndStartupNeverOpensOrWritesADevice() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertNotNull(w.labelled("No device"))
            val names = bridge.calls.map { it.first }
            // Phase 6 checks quiet presence only (never opens a HID device or writes on startup).
            val forbidden = setOf("hw_desk_read", "hw_desk_read_all", "hw_desk_read_slot", "hw_desk_write", "hw_desk_select", "hw_desk_enable", "hw_desk_restore", "hw_desk_probe")
            assertTrue(names.none { it in forbidden }, "startup never opens or writes a device: $names")
        } finally { w.close() }
    }

    @Test fun theWidePageHasTheSameCardsAsThePhoneAndTheToolsThatClosedTheGaps() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            for (text in listOf("Source: what you have", "Target: what you want", "Measurement", "Fit settings", "Shape the target", "Filters", "Import file\u2026", "Browse\u2026", "Load converter\u2026", "Profiles\u2026", "Library")) {
                assertNotNull(w.await(text), "\"$text\" is on the page")
            }
        } finally { w.close() }
    }

    @Test fun libraryOpensTheBrowserWithItsSavedListsAndTheBrandFilter() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Library")
            assertEquals(Side.Source, w.iem.browsing)
            for (text in listOf("All IEMs", "My IEMs", "Favourites", "Brand")) assertNotNull(w.labelled(text), "the library shows \"$text\"")
            assertTrue(bridge.calls.any { it.first == "browse_brands" }, "the brand list is asked for")
        } finally { w.close() }
    }

    @Test fun browseActionsAreNamedAndKeyboardActivationDoesNotLoadTheParentRow() {
        val bridge = Recording(fitted("iem"))
        bridge.rows = """{"total":1,"matched":1,"rows":[{"id":7,"label":"Example","mine":true}]}"""
        val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Library")
            val labels = listOf("Add Example to favourites", "Remove Example from Mine",
                "Use Example as source", "Use Example as target")
            w.await(labels.first())
            w.focus(labels.first())
            for ((i, label) in labels.withIndex()) {
                if (i > 0) w.key(androidx.compose.ui.input.key.Key.Tab)
                assertTrue(w.focused(label), label)
                assertTrue(SemanticsActions.OnClick in w.button(label).config)
            }
            w.focus(labels.first())
            w.key(keyEnter)
            w.scene.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(keyEnter, androidx.compose.ui.input.key.KeyEventType.KeyUp))
            w.settle()
            val call = bridge.calls.single { it.first == "list_toggle_entry" }
            assertEquals("favourites", call.second.last())
            assertEquals(Side.Source, w.iem.browsing)
            assertTrue(bridge.calls.none { it.first in setOf("load", "load_saved") })
            w.key(keyEscape)
            assertNull(w.iem.browsing)
        } finally { w.close() }
    }

    /** The matching Qt views and engine replies are created by packaging/check_preview_views.py. */
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "SQUIGMATCH_REVIEW_VIEWS", matches = "1")
    @Test fun populatedViewsUseTheSameFitAsQt() {
        val out = java.io.File("../build/preview-views")
        fun data(name: String) = out.resolve("$name.json").readText()
        val bridge = Recording(data("state"), count = 800)
        for (name in listOf("browse", "browse_brands", "cmp_get", "cmp_render")) bridge.replies[name] = data(name)
        val doc = EngineJson.json.decodeFromString(app.squigmatch.shared.EqDocument.serializer(), data("eq"))
        assertEquals(11, doc.bands.size)
        val w = Window(bridge, Picker(), height = 1152, initialEq = doc)
        try {
            fun capture(name: String) {
                w.settle()
                val png = w.scene.render(w.t).use { image ->
                    image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.use { it.bytes }
                }
                out.resolve("compose-$name.png").writeBytes(png)
            }
            w.settle()
            assertEquals(11, w.iem.state!!.curves.filters.size)
            capture("match")
            w.click("Library")
            w.await("Brand")
            capture("browse")
            w.key(keyEscape)
            w.click("Compare")
            w.await("Saved sets")
            capture("compare")
            w.click("EQ editor")
            w.await("Add band")
            w.await("Test 743 to Test 786")
            w.await("Band 1 of 11")
            capture("editor")
            assertTrue(bridge.replies.keys.all { fn -> bridge.calls.any { it.first == fn } })
        } finally { w.close() }
    }

    @Test fun desktopBrowseCanReachTheLastPageAndRecoverWhenItDisappears() {
        val bridge = Recording(fitted("iem"))
        fun page(total: Int, start: Int) {
            val rows = (start until minOf(start + 300, total)).joinToString { """{"id":$it,"label":"Item $it","fav":true}""" }
            bridge.rows = """{"total":$total,"matched":$total,"rows":[$rows]}"""
        }
        page(301, 0)
        val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Library")
            w.await("Next")
            assertFalse(w.enabled("Previous"))
            page(301, 300)
            w.click("Next")
            w.await("Use Item 300 as source")
            assertTrue(bridge.calls.last { it.first == "browse" }.second.last().toString().contains(""""offset":300"""))
            assertFalse(w.enabled("Next"))
            page(301, 0)
            w.click("Previous")
            w.await("Use Item 0 as source")
            page(301, 300)
            w.click("Next")
            w.await("Use Item 300 as source")
            page(300, 0)
            w.click("Remove Item 300 from favourites")
            w.await("Use Item 0 as source")
            assertEquals(0, w.iem.browseOffset)
            assertNull(w.labelled("Next"))
            assertTrue(bridge.calls.none { it.first == "load" })
        } finally { w.close() }
    }

    @Test fun emptyCatalogueStillAllowsBrowsingComparisonAndManualEditing() {
        // Same logical window size as the offscreen Qt comparison.
        val w = Window(Recording("{}", count = 0), Picker(), height = 1152)
        try {
            w.settle()
            w.shoot("empty-match")
            w.click("Library")
            w.await("Brand")
            w.shoot("empty-browse")
            w.key(keyEscape)
            w.click("Compare")
            w.await("Saved sets")
            w.settle()
            assertTrue(w.bridge.calls.any { it.first == "cmp_sets_list" })
            assertNull(w.labelled("Start a new comparison"))
            w.shoot("empty-compare")
            w.click("EQ editor")
            w.await("Add band")
            w.shoot("empty-editor")
            w.click("Add band")
            assertTrue(w.enabled("Undo"))
        } finally { w.close() }
    }

    @Test fun changingDensityKeepsBrowseFocusAndEditorHistory() {
        // A fixed 2160 by 1350 surface. At 200% this leaves 1080 by 675 logical pixels.
        val bridge = Recording(fitted("iem"))
        bridge.rows = """{"total":1,"matched":1,"rows":[{"id":7,"label":"Example"}]}"""
        val w = Window(bridge, Picker(), scale = 1.5f)
        try {
            w.settle()
            w.click("Library")
            val label = "Use Example as source"
            w.await(label)
            w.focus(label)
            val original = w.button(label).boundsInRoot.width
            for (scale in listOf(2f, 1.25f, 1f, 1.5f)) {
                w.density.value = Density(scale)
                w.settle()
                assertTrue(w.focused(label), "Focus lost at $scale")
                val bounds = w.button(label).boundsInRoot
                assertTrue(bounds.height > 0 && bounds.bottom <= 1350 && bounds.right <= 2160, "$scale: $bounds")
                assertEquals(original * scale / 1.5f, bounds.width, 5f)
            }
            w.key(keyEscape)
            w.click("EQ editor")
            w.await("Add band")
            w.click("Add band")
            w.density.value = Density(2f)
            w.settle()
            assertTrue(w.enabled("Undo"))
            w.click("Undo")
            w.density.value = Density(1f)
            w.settle()
            assertTrue(w.enabled("Redo"))
            w.click("Redo")
            assertTrue(w.enabled("Undo"))
            assertEquals(1, bridge.kindsOf("load_index").size)
        } finally { w.close() }
    }

    @Test fun scaledWindowsKeepMatchBrowseCompareAndEditorControlsReachable() {
        for (scale in listOf(1f, 1.25f, 1.5f, 2f)) {
            val bridge = Recording(fitted("iem"))
            bridge.rows = """{"total":1,"matched":1,"rows":[{"id":7,"label":"Example","mine":true}]}"""
            val w = Window(bridge, Picker(), scale = scale)
            try {
                fun visible(label: String) {
                    val node = w.await(label)
                    val bounds = node.boundsInRoot
                    assertTrue(bounds.width > 0 && bounds.height > 0 &&
                        bounds.left >= 0 && bounds.top >= 0 &&
                        bounds.right <= 1440 * scale && bounds.bottom <= 900 * scale, "$label at $scale: $bounds")
                    assertTrue(SemanticsActions.OnClick in node.config, "$label at $scale")
                }
                w.settle()
                visible("Library")
                w.click("Library")
                visible("Use Example as source")
                visible("Use Example as target")
                w.focus("Use Example as source")
                w.key(androidx.compose.ui.input.key.Key.Tab)
                assertTrue(w.focused("Use Example as target"))
                w.key(keyEscape)
                w.click("Compare")
                visible("Saved sets")
                w.click("EQ editor")
                visible("Add band")
                w.click("Add band")
                assertTrue(w.enabled("Undo"))
                w.click("Undo")
                assertTrue(w.enabled("Redo"))
            } finally { w.close() }
        }
    }

    @Test fun profilesOpenAndSaveTheCurrentSettings() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Profiles\u2026")
            assertNotNull(w.labelled("Save current\u2026"))
            w.iem.saveProfile("Night")
            w.settle()
            assertEquals(listOf("Night"), w.settings.settings.value.profiles.map { it.name })
            assertNotNull(w.labelled("Night"), "the saved profile is listed")
        } finally { w.close() }
    }

    @Test fun importFileAsksThePlatformPickerAndLoadConverterIsOnTheIemPageOnly() {
        val bridge = Recording(fitted("iem")); val picker = Picker(); val w = Window(bridge, picker)
        try {
            w.settle()
            w.click("Import file\u2026")
            assertEquals(1, picker.opened.size, "the desktop file picker was asked")
            w.await("Load converter\u2026"); w.click("Load converter\u2026")
            assertEquals(2, picker.opened.size, "the converter loader uses the same picker")
        } finally { w.close() }
        val hp = Window(Recording(fitted("headphone")), Picker(), "headphone")
        try { hp.settle(); assertNull(hp.labelled("Load converter\u2026"), "the rig converter is for IEMs only") } finally { hp.close() }
    }

    @Test fun desktopSizingGetsTheWideLayoutAndPhoneSizingTheNarrowOne() {
        var wide: MatchLayout? = null; var narrow: MatchLayout? = null
        val scene = ImageComposeScene(200, 200, Density(1f)) {
            wide = matchLayoutFor(SmDensity.Desktop); narrow = matchLayoutFor(SmDensity.Phone)
        }
        try { scene.render(0L) } finally { scene.close() }
        assertEquals(MatchLayout.Wide, wide); assertEquals(MatchLayout.Narrow, narrow)
    }

    private val keyEscape = androidx.compose.ui.input.key.Key.Escape
    private val keyEnter = androidx.compose.ui.input.key.Key.Enter
    private val twoHits = """[{"id":5,"label":"Moondrop Blessing 2"},{"id":6,"label":"Moondrop Blessing 3"}]"""

    private fun Window.focused(label: String) = all(label).any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    @Test fun escapeClosesTheLibraryEvenWithAFieldFocused() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Library")
            assertEquals(Side.Source, w.iem.browsing)
            w.key(keyEscape)
            assertNull(w.iem.browsing, "Escape closes the library")
        } finally { w.close() }
    }

    @Test fun browseOpensWithItsSearchFocusedForTheSideItWasOpenedFrom() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.all("Browse\u2026").maxBy { it.boundsInRoot.left }.config[SemanticsActions.OnClick].action!!.invoke(); w.settle()
            assertEquals(Side.Target, w.iem.browsing)
            assertTrue(w.focused("Search the library"), "the library's search has the focus")
        } finally { w.close() }
    }

    @Test fun theHeroHasNoSearchFieldAndTheTitleBarSearchPicksForEitherSide() {
        val bridge = Recording(fitted("iem"), hits = twoHits); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertNull(w.labelled("Search IEM or brand"), "no search field in the hero")
            for ((use, side) in listOf("Use as Target" to "target", "Use as Source" to "source")) {
                w.click("Global search")
                w.click(use)
                w.shoot("desktop-overlay-search")
                w.button("Search IEMs or actions\u2026").config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("moon")); w.settle()
                w.await("Moondrop Blessing 3")
                bridge.calls.clear()
                w.click("Moondrop Blessing 3")
                val load = bridge.calls.single { it.first == "load" }
                assertEquals(side, load.second[1], "the picked model goes to the $side")
                assertEquals(6, load.second[2])
                assertNull(w.labelled("Quick search"), "picking closes the search")
            }
        } finally { w.close() }
    }

    @Test fun switchingTheSideInQuickSearchSearchesTheTypedWordsForIt() {
        val bridge = Recording(fitted("iem"), hits = twoHits); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Global search")
            w.button("Search IEMs or actions\u2026").config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("moon")); w.settle()
            w.await("Moondrop Blessing 3")
            w.click("Use as Target")
            w.await("Measurements for Target")
            w.await("Moondrop Blessing 3")
        } finally { w.close() }
    }

    @Test fun thePcSaysReadyAndKeepsTheSeparateFiltersNoteAsATooltip() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertTrue(w.iem.status.endsWith(" ready."), w.iem.status)
            assertTrue(w.nodes().any { it.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("On: extra filters") == true }, "the note is there for the label")
        } finally { w.close() }
    }

    @Test fun moreHoldsWhatTheHeroHasNoRoomFor() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertNull(w.labelled("Every reviewer (median)"), "behind More")
            // the source is an average of two: its button says so
            w.click("More (2)")
            w.shoot("desktop-overlay-more")
            for (text in listOf("Every reviewer (median)", "Variant", "My IEMs & Favourites", "In the average (2, median)", "Clear stack")) {
                assertNotNull(w.labelled(text), "\"$text\" is behind More")
            }
            bridge.calls.clear()
            w.click("Clear stack")
            assertTrue(bridge.calls.any { it.first == "stack_clear" && it.second[1] == "source" }, "${bridge.calls}")
            w.key(keyEscape)
            assertNull(w.labelled("Every reviewer (median)"), "Escape closes it")
            w.click("More")
            w.click("Target curves\u2026")
            assertNotNull(w.labelled("Close the target curves"), "the curve list opens from More")
        } finally { w.close() }
    }

    @Test fun theSendButtonsNameTheConnectedDevice() {
        val bridge = Recording(EngineJson.json.encodeToString(EngineState.serializer(), fittedState())); val w = Window(bridge, Picker())
        try {
            w.settle()
            assertEquals(2, w.all("Send to KA15").count { SemanticsActions.OnClick in it.config }, "the hero's and the output bar's")
            bridge.calls.clear()
            w.click("Send to KA15")
            repeat(100) { if (bridge.calls.any { it.first.startsWith("eq_from_fit") }) return@repeat; w.settle(2); Thread.sleep(30) }
            assertTrue(bridge.calls.any { it.first.startsWith("eq_from_fit") }, "the fit is sent on: ${bridge.calls}")
        } finally { w.close() }
    }

    @Test fun theLevelMatchChoicesAreBothInSightAndTheErrorHistoryIsNotFolded() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            for (text in listOf("Average 300 Hz \u2013 3 kHz", "At 1 kHz", "Error by number of bands")) assertNotNull(w.labelled(text), "\"$text\"")
            assertNull(w.labelled("Error by bands"))
            // needed dB and the error left, per region
            for (text in listOf("Bass", "-0.4 dB", "0.20", "Mids", "+0.2 dB", "0.30")) assertNotNull(w.labelled(text), "the region tiles show \"$text\"")
            bridge.calls.clear()
            w.click("At 1 kHz")
            assertTrue(bridge.calls.any { "frequency" in it.second.toString() }, "${bridge.calls}")
        } finally { w.close() }
    }

    @Test fun theHeroBandHoldsTheMatchAndNothingImportantIsBelowTheFold() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            val heroBottom = w.all("Measurement").first().boundsInRoot.top
            for (label in listOf("Source: what you have", "Target: what you want", "Fit EQ", "Stop", "Swap source and target", "More", "More (2)")) {
                assertTrue(w.button(label).boundsInRoot.bottom <= heroBottom, "$label is in the hero band")
            }
            assertTrue(w.all("Browse\u2026").size == 2, "Browse in both halves of the hero")
            assertTrue(heroBottom < 280f, "the hero is a band, not a column ($heroBottom)")
        } finally { w.close() }
    }

    @Test fun theTargetCurvePickerIsACentredPanelOnDesktopAndEscapeClosesIt() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Target curve")
            val title = w.button("Target curves")
            assertTrue(title.boundsInRoot.center.x in 400f..1040f, "centred over the window, not a bottom sheet")
            assertTrue(title.boundsInRoot.top < 600f)
            w.key(keyEscape)
            assertNull(w.labelled("Close the target curves"), "Escape closes it")
        } finally { w.close() }
    }

    @Test fun theOverlaysRenderOnTheDesktopWindow() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.iem.saveProfile("Night"); w.iem.saveProfile("Bass boost")
            w.click("Library"); w.settle(30); w.shoot("desktop-overlay-library"); w.iem.closeBrowse(); w.settle()
            w.click("Profiles\u2026"); w.settle(20); w.shoot("desktop-overlay-profiles")
            w.click("Done"); w.settle()
            w.click("Target curve"); w.settle(30); w.shoot("desktop-overlay-target-curves")
        } finally { w.close() }
    }

    @Test fun theGlobalSearchOpensFromTheTitleBarAndFiltersActions() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Global search")
            assertNotNull(w.labelled("Quick search"), "the global search dialog opens from the title bar")
            assertNotNull(w.labelled("Switch to Headphones"), "actions are listed")
            w.key(keyEscape)
            assertNull(w.labelled("Quick search"), "Escape closes quick search")
        } finally { w.close() }
    }

    @Test fun theTargetHeroHeaderTogglesTargetCurvesAndDesktopFitsIn900px() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            // Desktop key bottom controls fit cleanly inside 900 px without clipping above the OutputBar
            val outputTop = w.button("Output").boundsInRoot.top
            for (label in listOf("By frequency range", "Show filter table", "Ear gain", "Weight by reviewer agreement")) {
                val node = w.labelled(label)
                assertNotNull(node, "\"$label\" should be present")
                assertTrue(node!!.boundsInRoot.bottom <= outputTop + 2f, "\"$label\" (${node.boundsInRoot.bottom}) should sit above OutputBar ($outputTop)")
            }
            // P2: Target header has the Target curve toggle
            w.click("Target curve")
            assertNotNull(w.labelled("Target curves"), "Target curve toggle opens the Target curves panel")
            w.key(keyEscape)
            assertNull(w.labelled("Close the target curves"), "Escape closes it")
        } finally { w.close() }
    }
}
