package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.SmTokens
import org.jetbrains.skia.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.chart.ChartLegend
import app.squigmatch.shared.chart.SeriesKey
import app.squigmatch.shared.chart.sampleChartData
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.match.ui.matchChartColors
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmFloatingBar
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertTrue
import app.squigmatch.shared.match.ui.MatchResultSlots
import java.io.File

/** The shared look: legend toggles, segmented boxes, and pictures in .design/overhaul/look/ (git-ignored) to look at. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class LookRenderTest {
    private val ocean = Appearance.spec("ocean")
    private val out = File("../../.design/overhaul/look").apply { mkdirs() }

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }

    private fun scene(width: Int, height: Int, mode: SmMode = SmMode.Light, density: SmDensity = SmDensity.Phone, content: @Composable () -> Unit): ImageComposeScene {
        val s = ImageComposeScene(width, height, Density(1f)) {
            SmTheme(ocean, mode, SmMaterial.Flat, density, DesktopFonts) { content() }
        }
        repeat(8) { s.render(it * 50_000_000L) }
        return s
    }

    private fun ImageComposeScene.save(name: String) =
        File(out, "$name.png").writeBytes(render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test fun aLegendChipTogglesItsCurveAndShowsThatItIsOff() {
        val hidden = mutableStateOf(emptySet<String>())
        for (mode in listOf(SmMode.Light, SmMode.Dark)) {
            hidden.value = emptySet()
            val s = scene(360, 130, mode) {
                SmPane(Modifier.fillMaxWidth()) {
                    ChartLegend(sampleChartData(), matchChartColors(), hidden.value, { k -> hidden.value = if (k in hidden.value) hidden.value - k else hidden.value + k })
                }
            }
            try {
                fun chip() = s.nodes().single { n ->
                    n.config.getOrNull(SemanticsActions.OnClick) != null && n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "EQ" } == true
                }
                assertEquals(ToggleableState.On, chip().config.getOrNull(SemanticsProperties.ToggleableState))
                chip().config[SemanticsActions.OnClick].action!!.invoke()
                repeat(6) { s.render(500_000_000L + it * 50_000_000L) }
                assertEquals(setOf(SeriesKey.EQ), hidden.value)
                assertEquals(ToggleableState.Off, chip().config.getOrNull(SemanticsProperties.ToggleableState))
                s.save("legend-$mode")
            } finally { s.close() }
        }
    }

    @Test fun aStretchedSegmentedBoxLeavesNoEmptyEnd() {
        val options = listOf("Filters", "Stacks", "APO text")
        val s = scene(360, 70) { SmSegmented(options, 0, {}, Modifier.fillMaxWidth()) }
        try {
            val segments = s.nodes().filter { it.config.getOrNull(SemanticsProperties.Selected) != null }.sortedBy { it.positionInRoot.x }
            assertEquals(3, segments.size)
            assertEquals(3f, segments.first().positionInRoot.x)
            assertEquals(357f, segments.last().let { it.positionInRoot.x + it.size.width })
        } finally { s.close() }
    }

    @Test fun textSitsAtTheFontsOwnSpacingWithCloseLines() {
        val s = scene(360, 100) { SmText("one\ntwo", maxLines = 2, size = 15.sp) }
        try {
            val node = s.nodes().single { it.config.getOrNull(SemanticsProperties.Text) != null }
            assertEquals(42, node.size.height, "two lines at 1.4 x 15 sp")
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals(0.sp, layouts.single().layoutInput.style.letterSpacing)
        } finally { s.close() }
    }

    @Test fun theGlassFloatingBarHidesWhatIsUnderIt() {
        val s = ImageComposeScene(360, 100, Density(1f)) {
            SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, SmDensity.Phone, DesktopFonts) {
                Box(Modifier.fillMaxSize().background(Color.Red)) { SmFloatingBar { SmText("bar") } }
            }
        }
        try {
            repeat(8) { s.render(it * 50_000_000L) }
            val pixels = Bitmap.makeFromImage(s.render(1_000_000_000L))
            val bar = SmTokens.of(ocean, SmMode.Dark, SmMaterial.Glass).s2
            assertEquals(bar.toArgb(), pixels.getColor(200, 30), "solid: none of the red shows through")
        } finally { s.close() }
    }

    @Test fun piecesAsPictures() {
        for (mode in listOf(SmMode.Light, SmMode.Dark)) {
            val s = scene(360, 480, mode) {
                SmPane(Modifier.fillMaxWidth(), spacing = 10.dp) {
                    SmSegmented(listOf("IEMs", "Headphones"), 0, {}, Modifier.fillMaxWidth())
                    SmSegmented(listOf("PK", "LSC", "HSC"), 1, {}, Modifier.fillMaxWidth())
                    SmSegmented(listOf("Average", "At 1 kHz"), 0, {})
                    SmSegmented(listOf("All", "AutoEQ", "OPRA"), 0, {}, Modifier.width(300.dp), equalWidth = true)
                    SmText("A two-line hint under a switch, long enough to wrap onto a second line on a phone.", maxLines = 3)
                    SmButton("Fit EQ", {}, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary)
                    SmFloatingBar {
                        Column(Modifier.weight(1f)) { SmText("0.90 dB"); SmText("error · 10 filters") }
                        SmButton("Stop", {})
                        SmButton("Send", {}, kind = SmButtonKind.Primary)
                    }
                }
            }
            try { s.save("pieces-$mode") } finally { s.close() }
        }
    }

    private val longName = "Thieaudio Monarch MkIV Anniversary Edition"

    private fun longState(connected: String?): EngineState = fittedState(connected).let { st ->
        val needed = listOf(1.2, -2.1, -0.2, -0.1, -0.2, -1.0, 9.0)
        val left = listOf(0.29, 0.30, 0.31, 0.30, 0.29, 0.87, 4.57)
        val regions = listOf("Sub-bass", "Bass", "Low mids", "Mids", "Presence", "Treble", "Air").mapIndexed { i, n -> app.squigmatch.shared.RangeRow(n, 20.0, 40.0, 0.0, 0.0, needed[i], left[i]) }
        st.copy(curves = st.curves.copy(ranges = regions), sides = st.sides.mapValues { (k, v) -> if (k == "target") v.copy(describe = "$longName (Bass Audio, 711)", short = longName) else v })
    }

    @Test fun thePhoneShowsTheGraphFirstAndTheBarSaysTheCardsError() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        val json = EngineJson.json.encodeToString(EngineState.serializer(), longState("FiiO KA15"))
        fun vm(kind: String) = MatchViewModel(Engine(CannedBridge(json)), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, settings)
        val iem = vm("iem"); val hp = vm("headphone")
        iem.start()
        var listened = 0
        // 915 dp less Android's status bar and the app's bottom bar
        val s = ImageComposeScene(412, 803, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, SmMode.Dark, SmMaterial.Glass, density = SmDensity.Phone, fonts = DesktopFonts) {
                    MatchScreen(iem, hp, "iem", {}, onSettings = {}, slots = MatchResultSlots(onToggleListen = { listened++ }))
                }
            }
        }
        try {
            var t = 0L
            fun settle() { repeat(30) { s.render(t); t += 50_000_000L } }
            fun labelled(label: String) = s.nodes().filter { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true || n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            }
            settle()
            File(out, "match-phone-first-screen.png").writeBytes(s.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            // the legend is under the graph (260 dp), so the whole graph is above the floating bar
            val legendTop = labelled("Source + EQ").single().positionInRoot.y
            // the 220 dp graph ends just above the legend: at least its upper 150 dp are clear of the floating bar (the bottom 70 dp)
            assertTrue(legendTop - 228 + 150 < 803 - 70, "the graph is on the first screen (legend at $legendTop)")
            for (text in listOf("Source: what you have", "Target: what you want", "Bass Audio", "Send to KA15", "APO \u00b7 Wavelet \u00b7 device")) assertTrue(labelled(text).isNotEmpty(), "\"$text\" is on the first screen")
            labelled("Listen to the EQ").first().config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(1, listened)
            // scrolled past the result card the bar shows the card's headline error, not the full-range one
            s.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, androidx.compose.ui.geometry.Offset(200f, 400f), scrollDelta = androidx.compose.ui.geometry.Offset(0f, 2000f))
            settle()
            File(out, "match-phone-scrolled.png").writeBytes(s.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            assertTrue(labelled("error \u00b7 10 filters").isNotEmpty(), "the bar now shows the fit")
            assertTrue(labelled("0.42 dB").isNotEmpty(), "with the headline error")
            assertTrue(labelled("0.90 dB").isEmpty(), "no second error figure")
        } finally { s.close(); scope.cancel() }
    }

    @Test fun theViewSwitchIsWholeOnANarrowPhone() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        val json = EngineJson.json.encodeToString(EngineState.serializer(), longState(null))
        fun vm(kind: String) = MatchViewModel(Engine(CannedBridge(json)), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, settings)
        val iem = vm("iem"); val hp = vm("headphone")
        iem.start()
        val s = ImageComposeScene(360, 1400, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, SmMode.Light, SmMaterial.Flat, density = SmDensity.Phone, fonts = DesktopFonts) { MatchScreen(iem, hp, "iem", {}, onSettings = {}) }
            }
        }
        try {
            repeat(30) { s.render(it * 50_000_000L) }
            for (text in listOf("Headphones", "APO text")) {
                val node = s.nodes().single { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true && n.config.getOrNull(SemanticsProperties.Selected) != null }
                assertTrue(node.size.width >= 48 && node.positionInRoot.x + node.size.width <= 360, "\"$text\" is whole: ${node.size.width} at ${node.positionInRoot.x}")
            }
        } finally { s.close(); scope.cancel() }
    }

    @Test fun theMatchScreenWithNoResultAndBlack() {
        val state = EngineJson.json.encodeToString(EngineState.serializer(), longState("FiiO KA15"))
        File(out, "match-wide-1100-Black.png").writeBytes(renderMatchPng(state, width = 1100, height = 800, appearance = Appearance(ocean, SmMode.Black, SmMaterial.Flat)))
        File(out, "match-wide-1440-glass.png").writeBytes(renderMatchPng(state, appearance = Appearance(ocean, SmMode.Dark, SmMaterial.Glass)))
    }

    @Test fun theMatchScreenAtEveryWidth() {
        val json = { st: EngineState -> EngineJson.json.encodeToString(EngineState.serializer(), st) }
        for (width in listOf(1100, 1440, 1920)) for ((mode, device) in listOf(SmMode.Light to "FiiO KA15", SmMode.Dark to null)) {
            File(out, "match-wide-$width-$mode.png").writeBytes(renderMatchPng(json(longState(device)), width = width, appearance = Appearance(ocean, mode, SmMaterial.Flat)))
        }
        File(out, "match-wide-1440-noresult.png").writeBytes(
            renderMatchPng(json(fittedState(null).copy(curves = app.squigmatch.shared.Curves())), appearance = Appearance(ocean, SmMode.Light, SmMaterial.Flat)),
        )
        for (width in listOf(360, 412)) for ((mode, material) in listOf(SmMode.Light to SmMaterial.Flat, SmMode.Dark to SmMaterial.Glass)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val services = inMemoryPlatformServices()
            val settings = services.settings.appSettings()
            fun vm(kind: String) = MatchViewModel(Engine(CannedBridge(json(longState("FiiO KA15")))), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, settings)
            val iem = vm("iem"); val hp = vm("headphone")
            iem.start()
            // tall enough to hold the chart and its legend under the summary
            val s = ImageComposeScene(width, 1400, Density(1f)) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(ocean, mode, material, density = SmDensity.Phone, fonts = DesktopFonts) { MatchScreen(iem, hp, "iem", {}, onSettings = {}) }
                }
            }
            try {
                repeat(30) { s.render(it * 50_000_000L) }
                File(out, "match-phone-$width-$mode.png").writeBytes(s.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            } finally { s.close(); scope.cancel() }
        }
    }
}
