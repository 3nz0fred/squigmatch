package app.squigmatch.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.components.SmSegmented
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private val LONG = listOf("Standard nozzle, foam tips", "Bass switch up, silicone tips", "Treble switch up, silicone tips")
private val SHORT = listOf("Default", "Alt")

/** Variant names are always read in full, and picking one changes its own side. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class VariantNamesTest {
    private val ocean = Appearance.spec("ocean")
    private val out = File("../../.design/overhaul/task15").apply { mkdirs() }

    private fun walk(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(walk(it)) } }

    private inner class Page(val scene: ImageComposeScene) {
        var t = 0L
        fun settle() = repeat(20) { scene.render(t); t += 50_000_000L }
        fun all(label: String) = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode).toList() }.filter { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }
        fun click(node: SemanticsNode) { node.config[SemanticsActions.OnClick].action!!(); settle() }
        /** The text is drawn whole: not cut, not squeezed to nothing, inside the window. */
        fun whole(node: SemanticsNode, width: Int, label: String) {
            val layouts = mutableListOf<TextLayoutResult>()
            fun textNode(n: SemanticsNode) = walk(n).first { SemanticsActions.GetTextLayoutResult in it.config }
            textNode(node).config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            val text = layouts.single()
            assertTrue((0 until text.lineCount).none { text.isLineEllipsized(it) } && text.getLineEnd(text.lineCount - 1, true) == label.length && node.size.width > 0, "\"$label\" is cut (${node.size.width} px)")
            assertTrue(node.boundsInRoot.left >= 0f && node.boundsInRoot.right <= width, "\"$label\" runs off: ${node.boundsInRoot}")
            assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f, "\"$label\" is clipped")
        }
        fun shoot(name: String) = File(out, "$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    private fun page(width: Int, height: Int, content: @Composable () -> Unit, block: Page.() -> Unit) {
        val s = ImageComposeScene(width, height, Density(1f), content = content)
        try { Page(s).apply { settle(); block() } } finally { s.close() }
    }

    private fun match(width: Int, variants: List<String>, calls: MutableList<Pair<String, List<Any?>>>, block: Page.() -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val base = fittedState(null)
        val json = EngineJson.json.encodeToString(EngineState.serializer(), base.copy(sides = base.sides.mapValues { it.value.copy(variants = variants, variant = 0) }))
        val canned = CannedBridge(json)
        val bridge = object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String { calls += fn to args; return canned.call(fn, args) }
        }
        fun vm(kind: String) = MatchViewModel(Engine(bridge), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, services.settings.appSettings())
        val iem = vm("iem"); val hp = vm("headphone")
        iem.start()
        for (side in Side.entries) iem.pick(side, SearchHit(5, "Moondrop Blessing 3"))
        calls.clear()
        val wide = width >= 900
        try {
            page(width, if (wide) 900 else 1000, {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, if (wide) SmDensity.Desktop else SmDensity.Phone, DesktopFonts) {
                        MatchScreen(iem, hp, "iem", {}, onSettings = {}, layout = if (wide) MatchLayout.Wide else MatchLayout.Narrow)
                    }
                }
            }, block)
        } finally { scope.cancel() }
    }

    private fun chosen(calls: List<Pair<String, List<Any?>>>) = calls.filter { it.first == "load" }.map { listOf(it.second[0], it.second[1], it.second[3]) }

    @Test fun longNamesAreChipsOnThePcAndEachPicksItsSide() {
        for (width in listOf(1100, 1440, 1920)) {
            val calls = mutableListOf<Pair<String, List<Any?>>>()
            match(width, LONG, calls) {
                shoot("variants-long-$width")
                for (name in LONG) {
                    val shown = all(name)
                    assertEquals(2, shown.size, "\"$name\" on both sides at $width")
                    shown.forEach { whole(it, width, name) }
                }
                click(all(LONG[2]).maxBy { it.boundsInRoot.left })
                assertEquals("target", chosen(calls).single()[1])
                assertEquals(2, chosen(calls).single()[2])
            }
        }
    }

    @Test fun longNamesAreOneChipThatOpensTheListOnThePhone() {
        for (width in listOf(360, 412)) {
            val calls = mutableListOf<Pair<String, List<Any?>>>()
            match(width, LONG, calls) {
                val chips = all(LONG[0])
                assertEquals(2, chips.size)
                chips.forEach { whole(it, width, LONG[0]) }
                assertTrue(all(LONG[1]).isEmpty())
                shoot("variants-long-$width")
                click(chips.maxBy { it.boundsInRoot.top })
                shoot("variants-long-$width-open")
                for (name in LONG.drop(1)) whole(all(name).single(), width, name)
                click(all(LONG[2]).single())
                assertEquals("target", chosen(calls).single()[1])
                assertEquals(2, chosen(calls).single()[2])
            }
        }
    }

    @Test fun theTargetsOwnBoxChangesTheTargetOnThePhone() {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        match(412, SHORT, calls) {
            val boxes = all("Alt").sortedBy { it.boundsInRoot.top }
            assertEquals(2, boxes.size)
            click(boxes[1])
            click(boxes[0])
            assertEquals(listOf("target", "source"), chosen(calls).map { it[1] })
        }
    }

    @Test fun aSegmentedBoxThatIsTooNarrowWrapsAndHidesNothing() {
        page(400, 200, {
            SmTheme(ocean, SmMode.Dark, SmMaterial.Flat, SmDensity.Phone, DesktopFonts) {
                Box(Modifier.width(260.dp)) { SmSegmented(LONG, 0, {}) }
            }
        }) {
            val tops = LONG.map { name -> all(name).single().also { whole(it, 260, name) }.boundsInRoot.top }
            assertEquals(3, tops.distinct().size, "one name to a row: $tops")
            shoot("segmented-too-narrow")
        }
    }
}
