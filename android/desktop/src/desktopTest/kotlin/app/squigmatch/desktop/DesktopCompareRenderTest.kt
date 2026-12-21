package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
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
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class DesktopCompareRenderTest {
    private val ocean = Appearance.spec("ocean")

    private fun fakeCompareBridge(): EngineBridge {
        val n = 128
        val freqs = List(n) { i -> (20.0 * Math.pow(1000.0, i / (n - 1.0))).toFloat() }
        fun curve(phase: Double, amp: Double) = List(n) { i -> (amp * sin(i / 14.0 + phase)).toFloat() }
        val state = CmpState(
            curves = listOf(
                CmpCurve("c1", label = "Moondrop Blessing 2", colour = "#5AA9FF", reviewer = "Adri-N", rig = "711"),
                CmpCurve("c2", label = "Tanchjim Oxygen", colour = "#FFA857", reviewer = "Aftersound", rig = "711"),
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
        val render = CmpRender(
            freqs = freqs,
            series = listOf(
                CmpSeries("c1", "Moondrop Blessing 2", "#5AA9FF", db = curve(0.0, 4.0).map { it }),
                CmpSeries("c2", "Tanchjim Oxygen", "#FFA857", db = curve(0.3, 3.6).map { it }),
                CmpSeries("r1", "Harman IE 2019", "#8A8F98", dashed = true, reference = true, db = curve(0.1, 3.2).map { it }),
            ),
            yRange = listOf(-10f, 10f),
            yCenter = 0f,
        )
        val sim = SimilarResult(
            freqs = freqs,
            base = SimilarBase("Moondrop Blessing 2", "Adri-N", "711", curve(0.0, 4.0)),
            rangeKey = "10k",
            rigPolicy = "same",
            trebleHalf = true,
            checked = 75,
            similar = listOf(
                SimilarRow(101, "Tanchjim Oxygen", "Aftersound", "711", 0, 0.85, curve(0.15, 3.9), curve(1.1, 1.4), 8, 0.17),
                SimilarRow(102, "Moondrop Kato", "Animagus", "711", 0, 1.00, curve(0.25, 3.7), curve(1.6, 1.8), 8, 0.21),
                SimilarRow(103, "Tripowin Olina", "Aftersound", "711", 0, 1.03, curve(0.4, 4.2), curve(0.8, 2.0), 8, 0.15),
                SimilarRow(104, "Hidition Viento B", "Elise Audio", "711", 0, 1.04, curve(0.55, 3.5), curve(2.1, 1.5), 8, 0.28),
                SimilarRow(105, "Moondrop Starfield", "Acho Reviews", "711", 0, 1.08, curve(0.7, 4.4), curve(1.4, 2.2), 8, 0.16),
                SimilarRow(106, "Truthear Hexa", "Adri-N", "711", 0, 1.12, curve(0.9, 3.3), List(n) { (1.8 * cos(it / 10.0)).toFloat() }, 8, 0.18),
            ),
        )
        return object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String = when (fn) {
                "load_index" -> """{"count":100}"""
                "cmp_get" -> EngineJson.json.encodeToString(CmpState.serializer(), state)
                "cmp_render" -> EngineJson.json.encodeToString(CmpRender.serializer(), render)
                "cmp_sets_list" -> "[]"
                "find_similar" -> EngineJson.json.encodeToString(SimilarResult.serializer(), sim)
                "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"
                "browse" -> """{"total":0,"matched":0,"rows":[]}"""
                else -> EngineJson.json.encodeToString(app.squigmatch.shared.EngineState.serializer(), fittedState(connected = null))
            }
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
}
