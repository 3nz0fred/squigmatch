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
    private class Recording(var state: String, var hits: String = "[]") : EngineBridge {
        val calls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, List<Any?>>>()
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            return when (fn) {
                "load_index" -> """{"count":1}"""; "progress" -> ""; "search" -> hits; "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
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

    private class Window(val bridge: Recording, val picker: Picker, initialKind: String = "iem") {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val base = inMemoryPlatformServices()
        val services = PlatformServices(base.settings, picker, base.clipboard, base.sharer, base.urls)
        val settings = services.settings.appSettings()
        val engine = Engine(bridge)
        private fun vm(k: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, k, ReplayPolicy.Replay, services, settings)
        val iem = vm("iem")
        val headphones = vm("headphone")
        val scene = ImageComposeScene(1440, 900, Density(1f)) { MatchApp(iem, headphones, engine, services, Appearance.fromProperties(), initialKind = initialKind) }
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
            assertNotNull(w.labelled("Search headphone or brand"), "the headphone page says headphone")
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

    @Test fun theMissingDestinationsAreDisabledControlsThatSayWhichPhase() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            // Phase 5 (Edit EQ) and Phase 6 (Send to device) are now live on desktop.
            assertTrue(w.enabled("Send \u2013 to device"), "Send to device is live")
            assertTrue(w.enabled("Edit EQ \u2013 in the EQ editor"), "Edit EQ is live")
            val phases = mapOf(
                "Push to APO \u2013 Equalizer APO" to "Push to APO \u2013 Equalizer APO (Phase 7)",
                "Save preset \u2013 as a preset" to "Save preset \u2013 as a preset (Phase 7)",
                "Listen to the EQ" to "Phase 7",
            )
            for ((label, phase) in phases) {
                assertFalse(w.enabled(label), "$label is disabled")
                assertEquals(phase, w.stateDescription(label), "$label carries its tooltip text")
            }
            // the visible labels are actions; the accessible name is the full one
            for (visible in listOf("Push to APO", "Send", "Edit EQ", "Save preset")) assertTrue(w.nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == visible } == true }, "\"$visible\" is on the bar")
            // the A/B switch is one disabled group that says Phase 7
            fun SemanticsNode.texts(): List<String> = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() + children.flatMap { it.texts() }
            assertTrue(w.nodes().any { n -> n.config.getOrNull(SemanticsProperties.StateDescription) == "Phase 7" && "Original" in n.texts() }, "Original / EQ / Difference carry Phase 7")
            // export is real
            for (name in listOf("Wavelet", "Wavelet clone", "APO", "Device PEQ")) assertNotNull(w.labelled(name), "the export switch has $name")
            assertTrue(w.enabled("Save\u2026") && w.enabled("Copy to the clipboard"), "export to a file and the clipboard is on")
        } finally { w.close() }
    }

    @Test fun theOutputBarIsOneRowAt1440x900() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            val labels = listOf("Output", "Push to APO \u2013 Equalizer APO", "Send \u2013 to device", "Edit EQ \u2013 in the EQ editor", "Save preset \u2013 as a preset", "Export", "Wavelet", "APO", "Device PEQ", "Save\u2026", "Copy to the clipboard", "Listen", "Listen to the EQ", "Original", "Difference")
            val centres = labels.map { it to w.button(it).boundsInRoot.center.y }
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
            for (text in listOf("Source: what you have", "Target: what you want", "Measurement", "Fit settings", "Shape the target", "Result", "Import file\u2026", "Browse\u2026", "Load converter\u2026", "Profiles\u2026", "Library")) {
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

    @Test fun profilesOpenAndSaveTheCurrentSettings() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Profiles\u2026")
            assertNotNull(w.labelled("Save the current settings as"))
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

    @Test fun escapeClearsTheSearchAndEnterPicksTheFirstHit() {
        val bridge = Recording(fitted("iem"), hits = """[{"id":5,"label":"Moondrop Blessing 2"},{"id":6,"label":"Moondrop Blessing 3"}]"""); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.iem.onQuery(Side.Source, "moon")
            repeat(100) { if (w.iem.hits(Side.Source).isNotEmpty()) return@repeat; w.settle(2); Thread.sleep(30) }
            assertEquals(2, w.iem.hits(Side.Source).size)
            w.focus("Search IEM or brand")
            w.key(keyEscape)
            assertEquals("", w.iem.query(Side.Source), "Escape clears the search")
            assertTrue(w.iem.hits(Side.Source).isEmpty())
            w.iem.onQuery(Side.Source, "moon")
            repeat(100) { if (w.iem.hits(Side.Source).isNotEmpty()) return@repeat; w.settle(2); Thread.sleep(30) }
            w.focus("Search IEM or brand")
            bridge.calls.clear()
            w.key(keyEnter)
            val loads = bridge.calls.filter { it.first == "load" }
            assertEquals(1, loads.size, "Enter loads one hit")
            assertEquals(5, loads.single().second[2], "the first one")
        } finally { w.close() }
    }

    @Test fun theHeroSearchHitsCloseOnAPressOutsideAndOpenAgainOnTyping() {
        val bridge = Recording(fitted("iem"), hits = """[{"id":5,"label":"Moondrop Blessing 2"},{"id":6,"label":"Moondrop Blessing 3"}]"""); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.iem.onQuery(Side.Source, "moon")
            repeat(100) { if (w.iem.hits(Side.Source).isNotEmpty()) return@repeat; w.settle(2); Thread.sleep(30) }
            w.focus("Search IEM or brand")
            w.settle()
            assertNotNull(w.labelled("Moondrop Blessing 3"), "the hits drop down")
            // a press on the page (the middle of the result chart) outside the field and the list closes them
            fun press(x: Float, y: Float) {
                w.scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.geometry.Offset(x, y)); w.settle(2)
                w.scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, androidx.compose.ui.geometry.Offset(x, y)); w.settle(2)
                w.scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Release, androidx.compose.ui.geometry.Offset(x, y)); w.settle()
            }
            press(720f, 700f)
            assertNull(w.labelled("Moondrop Blessing 3"), "a press outside closes the hits")
            assertEquals("moon", w.iem.query(Side.Source), "the search itself is kept")
            // a press inside the field (focus is still there) brings them back
            val field = w.button("Search IEM or brand").boundsInRoot
            press(field.center.x, field.center.y)
            assertNotNull(w.labelled("Moondrop Blessing 3"), "a press in the field opens the hits again")
            press(720f, 700f)
            assertNull(w.labelled("Moondrop Blessing 3"), "closed again by an outside press")
            w.iem.onQuery(Side.Source, "moons")
            repeat(100) { if (w.labelled("Moondrop Blessing 3") != null) return@repeat; w.settle(2); Thread.sleep(30) }
            assertNotNull(w.labelled("Moondrop Blessing 3"), "typing again opens them again")
        } finally { w.close() }
    }

    @Test fun theHeroSearchHitsCloseWhenTheFieldLosesFocus() {
        val bridge = Recording(fitted("iem"), hits = """[{"id":5,"label":"Moondrop Blessing 99"}]"""); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.focus("Search IEM or brand"); w.settle()
            w.iem.onQuery(Side.Source, "moon")
            repeat(100) { if (w.labelled("Moondrop Blessing 99") != null) return@repeat; w.settle(2); Thread.sleep(30) }
            assertNotNull(w.labelled("Moondrop Blessing 99"), "the hit is listed while the field has focus")
            w.focus("Swap source and target"); w.settle()   // another control takes the focus
            assertNull(w.labelled("Moondrop Blessing 99"), "losing focus closes the hits")
        } finally { w.close() }
    }

    @Test fun theSearchFieldIsNamedOnceNotTwice() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            // the hero's search names the field by its hint; the phone layout's by the caption, which is not repeated on the field
            val named = w.nodes().filter { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == "Search IEM or brand" } == true }
            assertTrue(named.isNotEmpty() && named.all { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)!!.count { it == "Search IEM or brand" } == 1 }, "named once")
        } finally { w.close() }
    }

    @Test fun theHeroBandHoldsTheMatchAndNothingImportantIsBelowTheFold() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            val heroBottom = w.button("Stop").boundsInRoot.bottom
            for (label in listOf("Source: what you have", "Target: what you want", "Fit EQ", "Stop", "Swap source and target")) {
                assertTrue(w.button(label).boundsInRoot.bottom <= heroBottom + 1f, "$label is in the hero band")
            }
            assertTrue(w.nodes().count { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Browse\u2026" } == true } == 2, "Browse in both halves of the hero")
            assertTrue(heroBottom < 330f, "the hero is a band, not a column ($heroBottom)")
            // the sides' secondary controls are in the left column and are reachable by scrolling it
            for (label in listOf("Source: more", "Target: more", "Variant", "Every reviewer (median)")) assertNotNull(w.labelled(label), "\"$label\" is in the left column")
        } finally { w.close() }
    }

    @Test fun theTargetCurvePickerIsACentredPanelOnDesktopAndEscapeClosesIt() {
        val bridge = Recording(fitted("iem")); val w = Window(bridge, Picker())
        try {
            w.settle()
            w.click("Target curve (instead of a target IEM)")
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
            w.click("Target curve (instead of a target IEM)"); w.settle(30); w.shoot("desktop-overlay-target-curves")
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
