package app.squigmatch.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Renders [content] off screen at [width] x [height] and returns the PNG bytes. */
fun renderPng(width: Int, height: Int, content: @Composable () -> Unit): ByteArray {
    val scene = ImageComposeScene(width, height, Density(1f)) { content() }
    try {
        var t = 0L
        repeat(30) { scene.render(t); t += 50_000_000L }   // let animations and the blur settle
        return scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
    } finally { scene.close() }
}

fun renderGalleryPng(spec: ThemeSpec, mode: SmMode, material: SmMaterial, width: Int = 1500, height: Int = 1320): ByteArray =
    renderPng(width, height) { SmGallery(spec, mode, material) }

fun renderPhoneGalleryPng(spec: ThemeSpec, mode: SmMode, material: SmMaterial): ByteArray =
    renderPng(420, 900) { SmPhoneGallery(spec, mode, material) }

/** `renderGallery <outDir>`: the design review pictures (gallery-*.png). */
object GalleryMain {
    @JvmStatic fun main(args: Array<String>) {
        val out = File(args.getOrNull(0) ?: ".design/overhaul/phase2").apply { mkdirs() }
        val themes = galleryThemes().associateBy { it.id }
        val ocean = themes.getValue("ocean")
        val jobs = listOf(
            Triple("dark-flat", SmMode.Dark, SmMaterial.Flat), Triple("light-flat", SmMode.Light, SmMaterial.Flat),
            Triple("dark-glass", SmMode.Dark, SmMaterial.Glass), Triple("black-flat", SmMode.Black, SmMaterial.Flat),
            Triple("light-glass", SmMode.Light, SmMaterial.Glass),
        )
        for ((name, mode, material) in jobs) File(out, "gallery-$name.png").also { it.writeBytes(renderGalleryPng(ocean, mode, material)); println("wrote $it") }
        for (id in listOf("amber", "mono", "high-contrast")) for (mode in listOf(SmMode.Dark, SmMode.Light))
            File(out, "gallery-$id-${mode.name.lowercase()}.png").also { it.writeBytes(renderGalleryPng(themes.getValue(id), mode, SmMaterial.Flat)); println("wrote $it") }
        File(out, "gallery-phone-dark-flat.png").also { it.writeBytes(renderPhoneGalleryPng(ocean, SmMode.Dark, SmMaterial.Flat)); println("wrote $it") }
        File(out, "gallery-phone-light-glass.png").also { it.writeBytes(renderPhoneGalleryPng(ocean, SmMode.Light, SmMaterial.Glass)); println("wrote $it") }
    }
}

/** `galleryWindow`: the gallery in a live window with a mode and material switch, to try the hover and press states with a real pointer. */
object GalleryWindowMain {
    @JvmStatic fun main(args: Array<String>) = application {
        Window(onCloseRequest = ::exitApplication, title = "SquigMatch design gallery", state = rememberWindowState(size = DpSize(1500.dp, 1000.dp))) {
            var mode by remember { mutableStateOf(0) }
            var material by remember { mutableStateOf(1) }
            var theme by remember { mutableStateOf(0) }
            val blur = System.getProperty("squigmatch.blur") != "false"
            if (System.getProperty("squigmatch.autoplay") == "true") androidx.compose.runtime.LaunchedEffect(Unit) { autoplay(blur, { mode = it }, { theme = it }); exitApplication() }
            val themes = remember { galleryThemes() }
            val spec = themes[theme]
            Column(Modifier.fillMaxSize()) {
                SmTheme(spec, SmMode.entries[mode], SmMaterial.entries[material], SmDensity.Desktop, DesktopFonts) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SmSegmented(SmMode.entries.map { it.name }, mode, { mode = it })
                        SmSegmented(SmMaterial.entries.map { it.name }, material, { material = it })
                        SmSegmented(themes.map { it.name }, theme, { theme = it })
                    }
                }
                SmGallery(spec, SmMode.entries[mode], SmMaterial.entries[material], scroll = true, blur = blur)
            }
        }
    }
}

/** Working-set size of this process in MB, from tasklist. */
private fun rssMb(): Long = ProcessBuilder("tasklist", "/FI", "PID eq ${ProcessHandle.current().pid()}", "/FO", "CSV", "/NH").start()
    .inputStream.bufferedReader().readText().split("\",\"").getOrNull(4)?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1

/** Memory check for glass: idle, then after cycling mode and theme for a while (what a user moving through the app does). Prints RSS. */
private suspend fun autoplay(blur: Boolean, setMode: (Int) -> Unit, setTheme: (Int) -> Unit) {
    kotlinx.coroutines.delay(8000)
    val idle = rssMb()
    val end = System.currentTimeMillis() + 15000
    var i = 0
    while (System.currentTimeMillis() < end) { setMode(i % 3); setTheme(i % 7); i++; kotlinx.coroutines.delay(150) }
    kotlinx.coroutines.delay(1500)
    println("RSS blur=$blur idle=${idle}MB after-interaction=${rssMb()}MB")
}
