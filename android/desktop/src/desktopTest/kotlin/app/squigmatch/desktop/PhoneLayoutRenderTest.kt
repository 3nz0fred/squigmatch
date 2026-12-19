package app.squigmatch.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmBandPicker
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmDeviceCard
import app.squigmatch.shared.ui.components.SmDeviceChip
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmFloatingBar
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmNumberField
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmResultFigure
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmStepLabel
import app.squigmatch.shared.ui.components.SmSwapRow
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.sin

/**
 * Renders the phone layout of the Android Match screen (Reference design 2, phone.html: "Match top" and "Match scrolled")
 * from the shared pieces at 390 x 844 dp, with sample data: the Android screen itself needs the engine and a device, so this
 * is the stand-in picture. Saves the PNGs to .design/overhaul/phase2/android-*.png (git-ignored) to look at.
 */
class PhoneLayoutRenderTest {
    private val ocean = galleryThemes().first { it.id == "ocean" }

    /** The same rule as the Android screen: the bar is measured, the page ends 16 dp above it ([toEnd] scrolls the page to its end to show that the last item clears the bar). */
    @Composable private fun Frame(toEnd: Boolean = false, bar: @Composable () -> Unit, content: @Composable () -> Unit) {
        val t = LocalSmTokens.current
        var barHeightPx by remember { mutableStateOf(0) }
        val barRoom = with(androidx.compose.ui.platform.LocalDensity.current) { barHeightPx.toDp() }
        val scroll = rememberScrollState()
        androidx.compose.runtime.LaunchedEffect(scroll.maxValue, toEnd) { if (toEnd) scroll.scrollTo(scroll.maxValue) }
        SmBackdrop(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.height(24.dp))   // the status bar's room
                SmPhoneBar(
                    "Match", chip = { SmDeviceChip("KA15") },
                    actions = { SmButton(null, {}, icon = Icons.Rounded.Settings, contentDescription = "Settings") },
                )
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(start = 12.dp, end = 12.dp, bottom = barRoom + 16.dp), Arrangement.spacedBy(10.dp)) { content() }
                Box(Modifier.height(80.dp).fillMaxWidth())   // the tab bar's room
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp).onSizeChanged { barHeightPx = it.height }.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { bar() }
        }
    }

    @Composable private fun Chart() {
        val t = LocalSmTokens.current
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            SmStepHeader("Result")
            Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                fun curve(colour: androidx.compose.ui.graphics.Color, w: Float, phase: Double, amp: Double) {
                    val p = Path()
                    for (i in 0..120) {
                        val x = size.width * i / 120
                        val y = size.height / 2 - (amp * sin(i / 14.0 + phase) * size.height / 5).toFloat()
                        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                    }
                    drawPath(p, colour, style = Stroke(w.dp.toPx()))
                }
                drawLine(t.line3, Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
                curve(t.tx, 1.1f, 0.0, 1.0); curve(t.sourceCurve, 1.3f, 0.7, 1.2); curve(t.acText, 2.4f, 0.05, 1.02)
            }
        }
    }

    @Composable private fun Top(toEnd: Boolean = false) = Frame(
        toEnd = toEnd, bar = {
            SmFloatingBar {
                Column(Modifier.weight(1f)) { SmText("Output", weight = FontWeight.SemiBold, size = 13.sp); SmText("APO · Wavelet · device", color = LocalSmTokens.current.tx2, size = 12.sp) }
                SmButton("Send to KA15", {}, kind = SmButtonKind.Tonal)
            }
        },
    ) {
        SmSegmented(listOf("IEMs", "Headphones"), 0, {}, Modifier.fillMaxWidth())
        SmPane(Modifier.fillMaxWidth(), spacing = 10.dp) {
            SmStepLabel(1, "Source: what you have")
            SmText("Moondrop Blessing 2", size = 17.sp, weight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmChip("Adri-N"); SmChip("711"); SmChip("Mine", icon = Icons.Rounded.Check, selected = true, onClick = {})
                SmChip("Favourite", icon = Icons.Rounded.Star, onClick = {})
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SmButton("Browse…", {}); SmButton("Import file…", {}); SmButton("+ Stack", {}) }
            SmSwapRow({})
            SmStepLabel(2, "Target: what you want")
            SmText("Thieaudio Monarch MkIV", size = 17.sp, weight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { SmChip("Bass Audio"); SmChip("711") }
        }
        SmPane(Modifier.fillMaxWidth(), spacing = 12.dp) {
            SmResultFigure("Error up to 8 kHz", "0.42 dB", from = "from 3.18", detail = "10 filters · preamp -4.6 dB")
            SmButton("Fit EQ", {}, Modifier.fillMaxWidth().height(56.dp), kind = SmButtonKind.Primary, icon = Icons.Rounded.AutoFixHigh, textSize = 16.sp)
        }
        Chart()
    }

    @Composable private fun Fit() = Frame(
        toEnd = true, bar = {
            SmFloatingBar {
                Column(Modifier.weight(1f)) { SmText("0.42 dB", color = LocalSmTokens.current.acText, weight = FontWeight.SemiBold, mono = true); SmText("error · 10 filters", color = LocalSmTokens.current.tx2, size = 12.sp) }
                SmButton("Fit EQ", {}, kind = SmButtonKind.Primary, icon = Icons.Rounded.AutoFixHigh, modifier = Modifier.height(44.dp))
            }
        },
    ) {
        SmPane(Modifier.fillMaxWidth(), spacing = 10.dp) {
            SmStepHeader("Fit settings", step = 3)
            SmDeviceCard("FiiO KA15", via = "connected", detail = "Up to 10 bands · limits set by the device")
            SmLabelled("Bands") { SmBandPicker(listOf(5, 8, 10, 15, 20, 30), 10, {}, enabled = { it <= 10 }) }
            SmSwitchRow("Max out", false, {}, hint = "as close as the device allows")
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                SmLabelled("Match from", Modifier.weight(1f)) { SmNumberField(20.0, {}, Modifier.fillMaxWidth(), unit = "Hz", decimals = 0) }
                SmLabelled("to", Modifier.weight(1f)) { SmNumberField(16000.0, {}, Modifier.fillMaxWidth(), unit = "Hz", decimals = 0) }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                SmLabelled("Max boost", Modifier.weight(1f)) { SmNumberField(12.0, {}, Modifier.fillMaxWidth(), unit = "dB", locked = true, lockedBy = "KA15") }
                SmLabelled("Max cut", Modifier.weight(1f)) { SmNumberField(-12.0, {}, Modifier.fillMaxWidth(), unit = "dB", locked = true, lockedBy = "KA15") }
            }
            SmSwitchRow("Shelf filters", true, {})
        }
        SmPane(Modifier.fillMaxWidth(), spacing = 8.dp) {
            SmStepHeader("Shape the target", step = 4, trailing = { SmButton("Reset", {}) })
            SmText("Bass", Modifier.padding(top = 4.dp))
            SmSlider(0.62f, {}, Modifier.fillMaxWidth(), origin = 0.5f, contentDescription = "Bass")
        }
    }

    private fun pixels(png: ByteArray): Bitmap = Bitmap.makeFromImage(Image.makeFromEncoded(png))

    @Test fun thePhoneLayoutRendersInDarkGlassLightFlatAndBlack() {
        val out = File("../../.design/overhaul/phase2").apply { mkdirs() }
        val jobs = listOf(
            Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("light-flat", SmMode.Light, SmMaterial.Flat), Triple("black", SmMode.Black, SmMaterial.Flat),
        )
        for ((name, mode, material) in jobs) for ((part, screen) in listOf<Pair<String, @Composable () -> Unit>>("top" to { Top() }, "top-end" to { Top(toEnd = true) }, "fit" to { Fit() })) {
            val png = renderPng(390, 844) { SmTheme(ocean, mode, material, density = SmDensity.Phone, fonts = DesktopFonts) { screen() } }
            File(out, "android-$name-$part.png").writeBytes(png)
            val bmp = pixels(png)
            assertEquals(390, bmp.width); assertEquals(844, bmp.height)
            val colours = HashSet<Int>()
            for (x in 0 until 390 step 5) for (y in 0 until 844 step 5) colours += bmp.getColor(x, y)
            assertTrue(colours.size > 25, "$name $part drew something: ${colours.size} colours")
        }
    }
}
