package app.squigmatch.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Curves
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.Filter
import app.squigmatch.shared.SideState
import app.squigmatch.shared.device.SidecarDeviceClient
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.ui.EqFitChoice
import app.squigmatch.shared.eq.ui.SharedEqEditorScreen
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.platform.LocalPlatformServices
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
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The EQ tab's Start from, Shape and Tone, through the whole window. */
@OptIn(InternalComposeUiApi::class)
class EqStartTabTest {
    private val calls = CopyOnWriteArrayList<Pair<String, List<Any?>>>()
    private val fit = EqDocument(-4.0, List(10) { EqBandDto("PK", 40.0 * (1 shl it), if (it % 2 == 0) 3.0 else -2.0, 1.2, true) })
    private val fitState = EngineState(
        sides = mapOf("source" to SideState(loaded = true, short = "Blessing 2"), "target" to SideState(loaded = true, short = "Harman")),
        curves = Curves(
            freqs = listOf(20f, 1000f, 20000f), src = listOf(1f, 0f, -1f), tgt = listOf(0f, 0f, 0f),
            filters = listOf(Filter("PK", 100.0, 3.0, 1.0)),
        ),
    )
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            return when (fn) {
                "eq_from_fit", "eq_from_text" -> EngineJson.json.encodeToString(EqDocument.serializer(), fit)
                "eq_export" -> """{"name":"eq.txt","text":"x"}"""
                "load_index" -> """{"count":1}"""
                "progress" -> ""
                "search", "browse_brands", "target_curves", "target_curve_list", "presets_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                else -> "{}"
            }
        }
    })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val services = inMemoryPlatformServices()

    @AfterEach fun stop() = scope.cancel()

    private fun editor() = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined)

    private fun matchVm(kind: String) =
        MatchViewModel(engine, scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, services.settings.appSettings())

    /** A match tab with a fit on it. */
    private fun fitted(kind: String): MatchViewModel {
        val withFit = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "load_index" -> """{"count":1}"""
                "progress" -> ""
                "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                else -> EngineJson.json.encodeToString(EngineState.serializer(), fitState)
            }
        })
        return MatchViewModel(withFit, scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, services.settings.appSettings())
            .also { it.ensureStarted() }
    }

    private class Scene(val scene: ImageComposeScene) {
        var t = 0L
        fun settle(frames: Int = 14) { repeat(frames) { scene.render(t); t += 50_000_000L } }
        private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence { yield(this@walk); children.forEach { yieldAll(it.walk()) } }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.rootSemanticsNode.walk().toList() }
        fun labelled(label: String): SemanticsNode? = nodes().firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
        fun node(label: String) = labelled(label) ?: error("no \"$label\" on the page")
        fun enabled(label: String) = SemanticsProperties.Disabled !in node(label).config
        fun click(label: String) {
            val pressable = nodes().firstOrNull { n ->
                SemanticsActions.OnClick in n.config && (n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                    n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
            }
            (pressable?.config?.getOrNull(SemanticsActions.OnClick)?.action ?: error("\"$label\" cannot be clicked"))()
            settle()
        }
        fun slider(label: String) = nodes().first { SemanticsActions.SetProgress in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
        fun slide(label: String, value: Float) { slider(label).config[SemanticsActions.SetProgress].action!!(value); settle() }
        /** For what is answered off the window's thread. */
        fun until(done: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!done() && System.currentTimeMillis() < end) { Thread.sleep(20); settle(2) }
            assertTrue(done(), "it never happened")
        }
        fun shoot(name: String) {
            val dir = System.getenv("EQ_PICS")?.let(::File) ?: File("build/eq-pics")
            dir.mkdirs()
            File(dir, "$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
    }

    private fun scene(width: Int, height: Int, content: @Composable () -> Unit, block: Scene.() -> Unit) {
        val s = Scene(ImageComposeScene(width, height, Density(1f), content = content))
        try { s.settle(); s.block() } finally { s.scene.close() }
    }

    private fun window(
        eq: SharedEqEditorViewModel, width: Int = 1366, height: Int = 768, mode: SmMode = SmMode.Dark,
        material: SmMaterial = SmMaterial.Glass, iem: MatchViewModel = matchVm("iem"), hp: MatchViewModel = matchVm("headphone"),
        device: SharedDeviceViewModel = noDevices(), tab: Int = 3,
        block: Scene.() -> Unit,
    ) = scene(width, height, {
        MatchApp(iem, hp, engine, services, Appearance(Appearance.spec("ocean"), mode, material), initialTab = tab, eqEditorViewModel = eq, deviceViewModel = device)
    }, block)

    private fun noDevices() = SharedDeviceViewModel(engine, SidecarDeviceClient(engine), scope, Dispatchers.Unconfined)

    private fun sent(fn: String, arg: Int = 0): EqDocument =
        EngineJson.json.decodeFromString(EqDocument.serializer(), calls.last { it.first == fn }.second[arg] as String)

    private fun shaped() = editor().also { it.loadDocument(fit.copy(bands = fit.bands.take(4)), "Mine"); it.chooseShape("bass_lift"); it.setTone("treble", 2.0) }

    private fun assertOutput(eq: SharedEqEditorViewModel, doc: EqDocument) {
        assertEquals(eq.ui.value.eq.outputBands.map { it.fc to it.gain }, doc.bands.map { it.fc to it.gain })
        assertTrue(doc.bands.size > eq.ui.value.eq.bands.size, "the layer is in it")
    }

    @Test fun aWaveletImportSaysItIsFittingAndThenHowClose() {
        val note = "Wavelet fit within 0.4 dB: 10 bands (20 Hz to 16 kHz)."
        for ((width, height) in listOf(1366 to 768, 1000 to 700)) {
            val eq = editor()
            window(eq, width, height) {
                eq.loadDocument(fit.copy(bands = fit.bands.take(10), warnings = listOf(note)), "a long name of an imported Wavelet file")
                settle(); shoot("wavelet-$width")
                assertNotNull(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith(note) } == true })
            }
        }
        val waiting = java.util.concurrent.CopyOnWriteArrayList<Runnable>()
        val held = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { waiting += block }
        }
        val eq = SharedEqEditorViewModel(engine, scope, held)
        window(eq) {
            eq.paste("GraphicEQ: 20 0; 1000 3")
            settle(); shoot("wavelet-fitting")
            assertNotNull(labelled("Fitting bands to the curve…"))
            assertTrue(!enabled("Paste")); assertTrue(!enabled("Import file"))
            click("Cancel")
            assertNull(labelled("Fitting bands to the curve…"))
            assertTrue(enabled("Paste"))
        }
    }

    @Test fun pushSaveCopySendAndListenCarryTheShapeAndTone() {
        val eq = shaped()
        window(eq) {
            click("Copy APO"); assertOutput(eq, sent("eq_export"))
            click("Save as preset\u2026"); click("Save"); until { calls.any { it.first == "presets_save" } }; assertOutput(eq, sent("presets_save", 1))
            click("Listen"); until { calls.any { it.first == "ab_desk_start" } }; assertOutput(eq, sent("ab_desk_start"))
            click("Push to APO"); until { calls.any { it.first == "apo_desk_preview" } }; assertOutput(eq, sent("apo_desk_preview"))
        }
        val device = noDevices()
        window(eq, device = device) {
            click("Send to device")
            assertOutput(eq, device.ui.value.handed!!.eq!!)
        }
    }

    @Test fun anEqLongerThanTheDeviceTakesIsStillSentWholeWithALineSayingSo() {
        val eq = shaped()
        eq.setDeviceLimits(EqShapeDeviceLimits(maxBands = 4))
        val device = noDevices()
        window(eq, device = device) {
            assertNotNull(labelled("The device takes 4 bands: it will be re-fitted, and you see the result first."))
            assertTrue(enabled("Push to APO")); assertTrue(enabled("Copy APO")); assertTrue(enabled("Save as preset\u2026"))
            click("Send to device")
            assertOutput(eq, device.ui.value.handed!!.eq!!)
        }
    }

    @Test fun myFitKeepsTheNameItWasMadeUnder() {
        var source = "Blessing 2"
        val renaming = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "load_index" -> """{"count":1}"""
                "progress" -> ""
                "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                else -> EngineJson.json.encodeToString(EngineState.serializer(), fitState.copy(sides = fitState.sides + ("source" to SideState(loaded = true, short = source))))
            }
        })
        val iem = MatchViewModel(renaming, scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, services, services.settings.appSettings())
        window(editor(), iem = iem) {
            iem.ensureStarted(); until { iem.fitName != null }
            source = "Something else"
            iem.refreshState(); until { iem.state?.side("source")?.short == "Something else" }; settle()
            assertNotNull(labelled("My IEM fit: Blessing 2 to Harman"))
        }
    }

    @Test fun moreThanTheLibraryHoldsBlocksSaveAsPreset() {
        val eq = editor().also { it.loadDocument(fit, "Mine"); it.chooseShape("bass_lift"); it.addAt(500.0, 2.0); it.addAt(700.0, 2.0) }
        assertEquals(13, eq.ui.value.eq.outputBands.size)
        window(eq) {
            assertTrue(!enabled("Save as preset\u2026"))
            assertNotNull(labelled("1 band too many: remove some"))
            assertTrue(enabled("Copy APO"))
        }
    }

    @Test fun myFitIsGreyedWithItsReasonUntilThereIsAFit() {
        window(editor()) {
            assertTrue(!enabled("My fit"))
            assertNotNull(labelled("Fit one on the IEM or Headphones tab"))
        }
    }

    @Test fun myFitStartsFromTheFitAndUndoBringsTheEqBack() {
        val eq = shaped()
        val before = eq.ui.value.eq
        window(eq, iem = fitted("iem"), hp = fitted("headphone")) {
            assertNotNull(labelled("My headphone fit: Blessing 2 to Harman"))
            click("My IEM fit: Blessing 2 to Harman")
            assertEquals("iem", calls.last { it.first == "eq_from_fit" }.second[0])
            assertEquals(10, eq.ui.value.eq.bands.size)
            assertTrue(eq.ui.value.eq.layer.isEmpty)
            assertNotNull(labelled("Replaced your EQ"))
            click("Undo")
            assertTrue(eq.ui.value.eq.sameContent(before))
            assertNull(labelled("Replaced your EQ"))
        }
    }

    @Test fun savedOrOnlineOpensThePresetsTab() = window(editor()) {
        click("Saved or online")
        assertNotNull(labelled("My Library"))
    }

    @Test fun theSlidersAndChipsChangeTheLayerAndResetPutsThemBack() {
        val eq = editor()
        window(eq) {
            click("Warm")
            assertEquals("warm", eq.ui.value.eq.layer.shape)
            assertNotNull(labelled("Fuller low end, softer top"))
            slide("Strength", 50f)
            assertEquals(50.0, eq.ui.value.eq.layer.strength)
            slide("Bass", 3f)
            assertEquals(3.0, eq.ui.value.eq.layer.tone("bass"))
            assertNotNull(labelled("Your bands"))
            click("Reset tone sliders")
            assertTrue(eq.ui.value.eq.layer.tones.isEmpty())
            click("Turn into bands")
            assertTrue(eq.ui.value.eq.layer.isEmpty)
            assertNull(labelled("Your bands"))
        }
    }

    @Test fun aMouseDragOnASliderIsOneUndoStepAndADoubleClickReturnsItToTheMiddle() {
        val eq = editor()
        window(eq) {
            val box = slider("Bass").boundsInRoot
            fun at(f: Float) = Offset(box.left + box.width * f, box.center.y)
            fun send(type: PointerEventType, o: Offset) { scene.sendPointerEvent(type, o, timeMillis = t / 1_000_000); settle(2) }
            send(PointerEventType.Press, at(0.55f))
            for (f in listOf(0.65f, 0.75f, 0.85f, 0.9f)) send(PointerEventType.Move, at(f))
            send(PointerEventType.Release, at(0.9f))
            val dragged = eq.ui.value.eq.layer.tone("bass")
            assertTrue(dragged > 4.0, "$dragged")
            eq.undo(); settle()
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"), "one step")
            eq.redo(); settle(30)
            assertEquals(dragged, eq.ui.value.eq.layer.tone("bass"))
            repeat(2) { send(PointerEventType.Press, at(0.3f)); send(PointerEventType.Release, at(0.3f)) }
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"))
            // the slider has the keyboard now: each arrow press is one step of its own
            repeat(2) { scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown)); settle() }
            assertEquals(1.0, eq.ui.value.eq.layer.tone("bass"))
            eq.undo(); settle()
            assertEquals(0.5, eq.ui.value.eq.layer.tone("bass"))
        }
    }

    @Test fun theNarrowPageHasTheSameBlocksInTheSameOrder() {
        val eq = shaped()
        scene(400, 4000, {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat, SmDensity.Phone, DesktopFonts) {
                    SharedEqEditorScreen(
                        eq, layout = MatchLayout.Narrow, onSendToDevice = {}, onOpenPresets = {}, onToggleListen = {},
                        onPushApo = { _, _ -> }, onSavePreset = { _, _ -> }, fits = listOf(EqFitChoice("iem", "Mine to Theirs")),
                    )
                }
            }
        }) {
            val order = listOf("Start from", "My IEM fit: Mine to Theirs", "Saved or online", "Shape", "Tone", "Bands", "Listen and send", "Save and share", "Band colours")
                .map { node(it).boundsInRoot.top }
            assertEquals(order.sorted(), order)
        }
    }

    private fun Scene.pointer(type: PointerEventType, o: Offset) { scene.sendPointerEvent(type, o, timeMillis = t / 1_000_000); settle(2) }
    private fun Scene.press(o: Offset) { pointer(PointerEventType.Press, o); pointer(PointerEventType.Release, o) }
    private fun Scene.along(label: String, f: Float) = slider(label).boundsInRoot.let { Offset(it.left + it.width * f, it.center.y) }
    private fun Scene.says(part: String) = nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { part in it.text } == true }
    private fun bandsOf(n: Int, preamp: Double = -4.0) =
        EqDocument(preamp, List(n) { EqBandDto("PK", 40.0 * Math.pow(1.6, it.toDouble()), if (it % 2 == 0) 2.0 else -2.0, 1.2, true) })

    @Test fun nothingMovesWhenTheReplacedLineGoesAndADoubleClickIsOneStep() {
        val eq = editor()
        window(eq, iem = fitted("iem")) {
            val before = slider("Bass").boundsInRoot.top
            click("My IEM fit: Blessing 2 to Harman")
            assertNotNull(labelled("Replaced your EQ"))
            assertEquals(before, slider("Bass").boundsInRoot.top, "it appears without moving anything")
            val o = along("Bass", 0.8f)
            press(o); press(o); settle()
            assertNull(labelled("Replaced your EQ"))
            assertEquals(before, slider("Bass").boundsInRoot.top)
            assertTrue(eq.ui.value.eq.layer.tones.isEmpty(), "${eq.ui.value.eq.layer.tones}")
            assertEquals(0.0, eq.ui.value.eq.layer.tone("warmth"), "the second press stayed on Bass")
        }
    }

    @Test fun aDragStraightAfterALoadIsOneStep() {
        val eq = editor()
        window(eq, iem = fitted("iem")) {
            click("My IEM fit: Blessing 2 to Harman")
            pointer(PointerEventType.Press, along("Bass", 0.6f))
            for (f in listOf(0.7f, 0.8f, 0.9f)) pointer(PointerEventType.Move, along("Bass", f))
            pointer(PointerEventType.Release, along("Bass", 0.9f))
            assertTrue(eq.ui.value.eq.layer.tone("bass") > 4.0)
            eq.undo(); settle()
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"))
        }
    }

    @Test fun aDoubleClickIsOneStepBackToTheValueBeforeIt() {
        val eq = editor()
        window(eq) {
            eq.setTone("bass", 4.0); settle()
            val o = along("Bass", 0.3f)
            press(o); press(o); settle()
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"))
            eq.undo(); settle()
            assertEquals(4.0, eq.ui.value.eq.layer.tone("bass"))
            eq.undo(); settle()
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"))
            assertTrue(!eq.ui.value.canUndo)
        }
    }

    @Test fun theNarrowPageDoesNotMoveEither() {
        val eq = editor().also { it.edit(0) { b -> b.copy(gain = 3.0) } }
        scene(400, 3000, {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat, SmDensity.Phone, DesktopFonts) {
                    SharedEqEditorScreen(eq, layout = MatchLayout.Narrow)
                }
            }
        }) {
            val before = slider("Bass").boundsInRoot.top
            click("Blank")
            assertNotNull(labelled("Replaced your EQ"))
            assertEquals(before, slider("Bass").boundsInRoot.top)
        }
    }

    @Test fun theNoRoomNoteAppearsOnlyWhenSomethingIsBlockedAndSaysHowMany() {
        val some = editor().also { it.loadDocument(bandsOf(8), "Fit") }
        window(some) { assertTrue(!says("No free bands"), "one greyed chip says why by itself") }
        val u = some.ui.value.eq
        val blocked = app.squigmatch.shared.eq.EqShapes.library().shapes.filter { !u.shapeFits(it.id) }
        assertTrue(blocked.isNotEmpty())
        window(some) {
            val says = node(blocked.first().label).let { n -> generateSequence(n) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsProperties.StateDescription) } }
            assertTrue(Regex("Needs \\d+ bands, 4 are free").matches(says), says)
        }
        val full = editor().also { it.loadDocument(bandsOf(12), "Fit") }
        window(full) {
            val e = full.ui.value.eq
            assertNotNull(labelled("No free bands: remove ${e.slidersMissing()}"))
        }
    }

    /** A slider, greyed ones too (they take no setProgress). */
    private fun Scene.track(label: String) = nodes().first { SemanticsProperties.ProgressBarRangeInfo in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
    private fun Scene.why(n: SemanticsNode) = generateSequence(n) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.StateDescription) }

    /** The smallest window, the left column scrolled to its end. */
    private fun Scene.scrollLeftColumnToTheEnd() {
        repeat(30) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(120f, 400f), scrollDelta = Offset(0f, 10f), timeMillis = t / 1_000_000); settle(2) }
        settle(30)
    }
    private fun Scene.tops() = listOf("Strength", "Tilt", "Bass", "Low volume").map { label ->
        nodes().first { SemanticsProperties.ProgressBarRangeInfo in it.config && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }.boundsInRoot.top
    }
    private fun loud() = editor().also { it.startBlank(); it.chooseShape("big_v"); it.setStrength(150.0); it.setTone("bass", 6.0); it.consumeMessage() }

    @Test fun aDoubleClickAtTheEndOfTheColumnStaysOnItsSlider() {
        val eq = loud()
        window(eq, 1000, 640) {
            scrollLeftColumnToTheEnd()
            assertTrue(says("Boost limited to +12 dB"))
            val before = tops()
            val o = along("Bass", 0.1f)
            press(o); press(o); settle()
            assertEquals(before, tops(), "nothing in the column changes height")
            assertEquals(0.0, eq.ui.value.eq.layer.tone("bass"))
            assertEquals(0.0, eq.ui.value.eq.layer.tone("tilt"))
            shoot("small-end-after-reset")
        }
    }

    @Test fun choosingFlatAtTheEndOfTheColumnMovesNothing() {
        val eq = loud()
        window(eq, 1000, 640) {
            scrollLeftColumnToTheEnd()
            shoot("small-end")
            val before = tops()
            click("Flat")
            assertEquals("flat", eq.ui.value.eq.layer.shape)
            assertEquals(before, tops())
            shoot("small-end-flat")
        }
    }

    @Test fun aGreyTurnIntoBandsAndAGreySliderSayWhy() {
        val full = editor().also { it.startBlank(); it.chooseShape("w"); it.setTone("bass", 3.0); it.setTone("tilt", 2.0) }
        window(full) {
            assertTrue(!enabled("Turn into bands"))
            assertEquals("Needs 8 bands, 7 are free", why(node("Turn into bands")))
        }
        val eleven = editor().also { it.loadDocument(bandsOf(11), "Fit") }
        window(eleven) {
            assertTrue(!says("No free bands"), "the one-band sliders still work")
            assertEquals("Needs 2 bands, 1 is free", why(track("Tilt")))
            assertEquals("Needs 2 bands, 1 is free", why(track("Low volume")))
            assertNull(why(track("Bass")))
        }
    }

    @Test fun aClickIntoANumberFieldAndOutAgainChangesNothing() {
        val eq = editor()
        window(eq) {
            eq.loadDocument(bandsOf(3, preamp = -9.27), "Fit"); eq.setAutoClip(true); settle()
            val preamp = nodes().filter { SemanticsActions.SetText in it.config }.first { it.boundsInRoot.top in 48f..120f && it.boundsInRoot.left > 800 }
            press(preamp.boundsInRoot.center); settle(20)
            press(along("Bass", 1f).copy(x = slider("Bass").boundsInRoot.right + 30f)); settle(20)
            assertEquals(-9.27, eq.ui.value.eq.preamp)
            assertTrue(eq.ui.value.autoClip)
        }
    }

    @Test fun theBandTypesSayWhatTheyAreAndStillTakeAClick() {
        val eq = editor().also { it.loadDocument(bandsOf(3), "Mine") }
        window(eq) {
            val hsc = node("HSC").boundsInRoot.center
            assertNull(labelled("High shelf"))
            assertTrue(nodes().filter { SemanticsActions.OnLongClick in it.config }.any {
                it.config[SemanticsActions.OnLongClick].action!!.invoke(); settle(3)
                labelled("High shelf") != null
            }, "no tooltip says High shelf")
            settle(60)
            press(hsc); settle()
            assertEquals("HSC", eq.ui.value.eq.band(eq.ui.value.eq.selected)?.type)
        }
    }

    @Test fun theTopBarNameIsShownWholeOnHover() {
        val long = "Very Long Manufacturer Name Model Number Seven Special Edition to Another Very Long Target Name"
        val eq = editor().also { it.loadDocument(bandsOf(3), long) }
        window(eq) {
            fun shown() = nodes().count { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == long } == true }
            val before = shown()
            // each tooltip on the page is asked to show, as a long press does
            assertTrue(nodes().filter { SemanticsActions.OnLongClick in it.config }.any {
                it.config[SemanticsActions.OnLongClick].action!!.invoke(); settle(3)
                shown() > before
            }, "no tooltip shows the whole name")
        }
    }

    @Test fun aFlatEqIsNotPickedForTheDeviceOverAFit() {
        val device = noDevices()
        window(editor(), iem = fitted("iem"), device = device, tab = 4) {
            until { device.ui.value.selectedQuickId != null }
            assertEquals("iem", device.ui.value.selectedQuickId)
        }
        val alone = noDevices()
        window(editor(), device = alone, tab = 4) {
            settle(30)
            assertNull(alone.ui.value.selectedQuickId, "nothing is picked for the user")
            alone.selectQuickLoad("editor"); settle()
            assertEquals("editor", alone.ui.value.selectedQuickId, "but it can be picked")
        }
        val zero = noDevices()
        val none = editor().also { it.startBlank(); it.chooseShape("bass_lift"); it.setStrength(0.0) }
        window(none, iem = fitted("iem"), device = zero, tab = 4) {
            until { zero.ui.value.selectedQuickId != null }
            assertEquals("iem", zero.ui.value.selectedQuickId, "a shape at 0 % does nothing")
        }
        val used = noDevices()
        window(shaped(), iem = fitted("iem"), device = used, tab = 4) { settle(30); assertEquals("editor", used.ui.value.selectedQuickId) }
    }

    @Test fun aToneSliderDraggedThroughZeroWithNoRoomLeftStaysUnderTheMouse() {
        val eq = editor().also { it.loadDocument(bandsOf(11), "Mine"); it.setTone("bass", 6.0); it.addAt(9000.0, 3.0) }
        window(eq) {
            pointer(PointerEventType.Press, along("Bass", 0.85f))
            for (f in listOf(0.7f, 0.5f, 0.3f)) pointer(PointerEventType.Move, along("Bass", f))
            assertTrue(eq.ui.value.eq.layer.tone("bass") < 0.0, "${eq.ui.value.eq.layer.tones}")
            for (f in listOf(0.5f, 0.8f)) pointer(PointerEventType.Move, along("Bass", f))
            pointer(PointerEventType.Release, along("Bass", 0.8f)); settle()
            assertTrue(eq.ui.value.eq.layer.tone("bass") > 0.0, "${eq.ui.value.eq.layer.tones}")
        }
    }

    @Test fun closingDuringADragKeepsIt() {
        val store = services.settings.open("eq_editor")
        val eq = SharedEqEditorViewModel(engine, scope, Dispatchers.Unconfined, store = store)
        var closing by mutableStateOf(false)
        var keptAtClose: String? = null
        val iem = matchVm("iem"); val hp = matchVm("headphone"); val device = noDevices()
        scene(1366, 768, {
            MatchApp(
                iem, hp, engine, services, Appearance(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Glass), initialTab = 3,
                eqEditorViewModel = eq, deviceViewModel = device, closeRequested = closing, onClose = { keptAtClose = store.getString("state") },
            )
        }) {
            pointer(PointerEventType.Press, along("Bass", 0.55f))
            pointer(PointerEventType.Move, along("Bass", 0.9f))
            closing = true
            until { keptAtClose != null || nodes().isEmpty() }
            assertTrue("tones" in keptAtClose.orEmpty(), "$keptAtClose")
        }
    }

    @Test fun picturesOfTheReplacedLineAndNoRoom() {
        for (mode in listOf(SmMode.Dark, SmMode.Light)) {
            for ((w, h) in listOf(1366 to 768, 1000 to 640)) {
                val eq = editor().also { it.loadDocument(bandsOf(10), "Very Long Manufacturer Name Model Seven to Another Long Target Name") ; it.consumeMessage() }
                window(eq, w, h, mode, SmMaterial.Flat) { shoot("replaced-$w-${mode.name.lowercase()}") }
            }
            val eq = editor().also { it.loadDocument(bandsOf(12), "Full"); it.consumeMessage() }
            scene(400, 2600, {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(Appearance.spec("ocean"), mode, SmMaterial.Flat, SmDensity.Phone, DesktopFonts) {
                        SharedEqEditorScreen(eq, layout = MatchLayout.Narrow)
                    }
                }
            }) { shoot("replaced-400-${mode.name.lowercase()}") }
        }
    }

    @Test fun pictures() {
        val long = "Very Long Manufacturer Name Model Number Seven Special Edition to Another Very Long Target Name 2023 Revision"
        val iem = fitted("iem")
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) {
            val material = if (mode == SmMode.Light) SmMaterial.Flat else SmMaterial.Glass
            for ((w, h) in listOf(1366 to 768, 1920 to 1080, 1000 to 640)) {
                window(shaped().also { it.consumeMessage() }, w, h, mode, material, iem = iem) { shoot("wide-$w-${mode.name.lowercase()}") }
            }
            // the fullest the left column gets: two long fits, the replaced line, every note
            val full = editor().also { vm ->
                vm.setDeviceLimits(EqShapeDeviceLimits(shelves = false))
                vm.loadDocument(fit.copy(bands = fit.bands.take(5)), long)
                vm.chooseShape("big_v"); vm.setTone("low_volume", 8.0); vm.setTone("bass", 8.0); vm.setTone("treble", 6.0)
                vm.consumeMessage()
            }
            scene(1366, 724, {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                        app.squigmatch.shared.ui.components.SmBackdrop(blur = false, windowBacked = false) {
                            SharedEqEditorScreen(
                                full, layout = MatchLayout.Wide, onSendToDevice = {}, onOpenPresets = {}, onToggleListen = {},
                                onPushApo = { _, _ -> }, onSavePreset = { _, _ -> }, onListenMode = {}, sendLabel = "Send to KA15",
                                fits = listOf(EqFitChoice("iem", long), EqFitChoice("headphone", long)),
                            )
                        }
                    }
                }
            }) { shoot("full-1366-${mode.name.lowercase()}") }
            scene(400, 2600, {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Phone, DesktopFonts) {
                        SharedEqEditorScreen(
                            full, layout = MatchLayout.Narrow, onSendToDevice = {}, onOpenPresets = {}, onToggleListen = {},
                            onPushApo = { _, _ -> }, onSavePreset = { _, _ -> }, onListenMode = {},
                            fits = listOf(EqFitChoice("iem", long), EqFitChoice("headphone", "HD 600 to Harman")),
                        )
                    }
                }
            }) { shoot("narrow-400-${mode.name.lowercase()}") }
        }
    }
}
