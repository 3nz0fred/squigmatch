package app.squigmatch.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Curves
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.Filter
import app.squigmatch.shared.Format
import app.squigmatch.shared.RangeRow
import app.squigmatch.shared.SavedItem
import app.squigmatch.shared.Settings
import app.squigmatch.shared.SideState
import app.squigmatch.shared.StackMember
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.match.ui.MatchScreen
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

/**
 * Renders the REAL shared Match screen (app.squigmatch.shared.match.ui.MatchScreen) over a real MatchViewModel whose engine
 * is a canned bridge, at 390 x 844 dp phone density, in Dark+Glass, Light+Flat and Black. The pictures go to
 * .design/overhaul/phase3/ (git-ignored): the top of the page, scrolled to the fit settings, and scrolled to the end.
 */
class MatchScreenRenderTest {
    private val ocean = galleryThemes().first { it.id == "ocean" }

    private fun fitted(): EngineState = fittedState()

    private fun scene(state: EngineState, mode: SmMode, material: SmMaterial, scrolls: List<Float>): List<ByteArray> {
        val json = EngineJson.json.encodeToString(EngineState.serializer(), state)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val services = inMemoryPlatformServices()
        val settings = services.settings.appSettings()
        fun vm(kind: String) = MatchViewModel(Engine(CannedBridge(json)), scope, Dispatchers.Unconfined, kind, ReplayPolicy.None, services, settings)
        val iem = vm("iem"); val hp = vm("headphone")
        iem.start()
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            CompositionLocalProvider(LocalPlatformServices provides services) {
                SmTheme(ocean, mode, material, density = SmDensity.Phone, fonts = DesktopFonts) {
                    MatchScreen(iem, hp, "iem", {}, onSettings = {})
                }
            }
        }
        try {
            var t = 0L
            fun settle() { repeat(30) { scene.render(t); t += 50_000_000L } }
            settle()
            val out = mutableListOf<ByteArray>()
            for (dy in scrolls) {
                if (dy != 0f) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 400f), scrollDelta = Offset(0f, dy)); settle() }
                out += scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            }
            return out
        } finally { scene.close(); scope.cancel() }
    }

    @Test fun theRealMatchScreenRendersInDarkGlassLightFlatAndBlack() {
        val out = File("../../.design/overhaul/phase3").apply { mkdirs() }
        val jobs = listOf(Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("light-flat", SmMode.Light, SmMaterial.Flat), Triple("black", SmMode.Black, SmMaterial.Flat))
        for ((name, mode, material) in jobs) {
            val shots = scene(fitted(), mode, material, listOf(0f, 40f, 40f, 400f))
            shots.forEachIndexed { i, png ->
                File(out, "match-$name-$i.png").writeBytes(png)
                val bmp = Bitmap.makeFromImage(Image.makeFromEncoded(png))
                assertEquals(390, bmp.width); assertEquals(844, bmp.height)
                val colours = HashSet<Int>()
                for (x in 0 until 390 step 5) for (y in 0 until 844 step 5) colours += bmp.getColor(x, y)
                assertTrue(colours.size > 25, "$name $i drew something: ${colours.size} colours")
            }
        }
    }
}

/** A state with both sides loaded and a fit result, as the engine answers after Fit EQ (a connected KA15, saved lists, export formats). */
internal fun fittedState(connected: String? = "FiiO KA15", kind: String = "iem"): EngineState {
    val n = 120
    val freqs = List(n) { i -> (20.0 * Math.pow(1000.0, i / (n - 1.0))).toFloat() }
    fun curve(phase: Double, amp: Double, off: Double = 0.0) = List<Float?>(n) { i -> (off + amp * sin(i / 14.0 + phase)).toFloat() }
    val iem = EngineState(
        indexCount = 5421, connected = connected, devices = listOf("FiiO KA15", "Generic parametric"),
        sides = mapOf(
            "source" to SideState(loaded = true, describe = "Moondrop Blessing 2 (Adri-N, 711)", short = "Blessing 2", variants = listOf("Default", "Alt"), rig = "711", reviewers = 3,
                mine = true, stack = listOf(StackMember(0, "Blessing 2", "Adri-N", "Default", "711"), StackMember(1, "Blessing 2", "Hexa", "Default", "711"))),
            "target" to SideState(loaded = true, describe = "Thieaudio Monarch MkIV (Bass Audio, 711)", short = "Monarch", favourite = true, rig = "711", reviewers = 1),
        ),
        settings = if (connected != null) Settings(nBands = 10, device = connected, deviceConnected = true, bandCap = 10, locked = mapOf("boost" to "KA15", "cut" to "KA15")) else Settings(nBands = 10, device = "Generic parametric"),
        saved = listOf(SavedItem(1, "Moondrop Blessing 2", "owned"), SavedItem(2, "Thieaudio Monarch MkIV", "favourites")),
        formats = listOf(Format("wavelet", "Wavelet (GraphicEQ)"), Format("wavelet-clone", "Wavelet, smoothed clone"), Format("apo", "ParametricEQ: Poweramp, Equalizer APO, Peace"), Format("device", "Device PEQ table (Qudelix, dongle apps)")),
        placeboBands = 30, summary = "0.42 dB error",
        curves = Curves(
            freqs = freqs, src = curve(0.7, 4.0, 60.0), tgt = curve(0.0, 3.0, 60.0), post = curve(0.05, 3.1, 60.0), eq = curve(2.0, 2.0), err = curve(1.0, 0.4),
            filters = List(10) { Filter("PK", 60.0 * (it + 1) * (it + 1), 2.0 * cos(it.toDouble()), 1.2) }, preamp = -4.6,
            errorBefore = 3.18, errorAfter = 0.42, errorFullBefore = 3.9, errorFullAfter = 0.9,
            ranges = listOf(RangeRow("Bass", 20.0, 250.0, 1.2, 0.8, -0.4, 0.2), RangeRow("Mids", 250.0, 4000.0, 0.1, 0.3, 0.2, 0.3)),
            history = listOf(listOf(1.0, 2.4), listOf(5.0, 1.1), listOf(10.0, 0.42)),
            notes = listOf("Measured on the 711 rig."),
        ),
    )
    if (kind == "iem") return iem
    fun side(name: String, short: String, reviewer: String) = SideState(loaded = true, describe = "$name ($reviewer, GRAS)", short = short, variants = listOf("Default"), rig = "GRAS", reviewers = 2,
        stack = listOf(StackMember(0, short, reviewer, "Default", "GRAS")))
    return iem.copy(
        kind = "headphone", noun = "headphone", nounPlural = "headphones", indexCount = 1893, placeboBands = 30,
        sides = mapOf("source" to side("Sennheiser HD 650", "HD 650", "Oratory1990"), "target" to side("Sennheiser HD 800", "HD 800", "Oratory1990")),
        saved = listOf(SavedItem(1, "Sennheiser HD 650", "owned"), SavedItem(2, "Sennheiser HD 800", "favourites")),
    )
}

