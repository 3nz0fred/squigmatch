package app.squigmatch.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.apo.ApoPreviewDto
import app.squigmatch.shared.apo.ApoPushDialog
import app.squigmatch.shared.apo.ApoPushUi
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The administrator question before and during Windows' own prompt, and closing meanwhile, in all six looks. */
class DesktopApoAdminRenderTest {
    private fun outDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() } ?: start
        return File(root, ".design/overhaul/apo").also { it.mkdirs() }
    }

    private val ui = ApoPushUi(
        ApoPreviewDto(file = "Blessing 2 to Monarch MkIV.txt"),
        askAdmin = "There is no permission to write to Equalizer APO's folder, so nothing was changed. SquigMatch can " +
            "do it as administrator: Windows will ask you first.",
    )

    private val dialogs: List<Pair<String, @Composable () -> Unit>> = listOf(
        "admin" to { ApoPushDialog(ui, {}, {}, {}, {}) },
        "admin-waiting" to { ApoPushDialog(ui.copy(busy = true, pushing = true, admin = true), {}, {}, {}, {}) },
        "admin-close-wait" to { CloseWaitDialog("Waiting for Windows permission to write to Equalizer APO…", {}, permission = true) },
        "admin-closing" to { CloseWaitDialog("", {}, closing = true, permission = true) },
    )

    @Test
    fun renderTheAdministratorDialogs() {
        val dir = outDir()
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) for (material in listOf(SmMaterial.Flat, SmMaterial.Glass)) {
            for ((name, content) in dialogs) {
                val scene = ImageComposeScene(720, 460, Density(1f)) {
                    SmTheme(Appearance.spec("ocean"), mode, material, SmDensity.Desktop, DesktopFonts) {
                        SmBackdrop(blur = false, windowBacked = false) { content() }
                    }
                }
                try {
                    var t = 0L
                    repeat(12) { scene.render(t); t += 50_000_000L }
                    val out = File(dir, "$name-${mode.name}-${material.name}.png".lowercase())
                    out.writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    assertTrue(out.length() > 3_000, out.name)
                } finally {
                    scene.close()
                }
            }
        }
    }
}
