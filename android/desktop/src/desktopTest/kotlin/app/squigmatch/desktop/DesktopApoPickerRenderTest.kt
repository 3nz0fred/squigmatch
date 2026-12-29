package app.squigmatch.desktop

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.apo.ApoAssignmentDto
import app.squigmatch.shared.apo.ApoOutputChoice
import app.squigmatch.shared.apo.ApoOutputsSection
import app.squigmatch.shared.apo.ApoOutputsUi
import app.squigmatch.shared.apo.ApoOwnProfileDto
import app.squigmatch.shared.apo.ApoPreviewDto
import app.squigmatch.shared.apo.ApoPushDialog
import app.squigmatch.shared.apo.ApoPushUi
import app.squigmatch.shared.apo.ApoRemoveDialog
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The output picker, the list of profiles in Settings and the remove question, in all six looks. */
class DesktopApoPickerRenderTest {
    private fun outDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() } ?: start
        return File(root, ".design/overhaul/apo").also { it.mkdirs() }
    }

    private val push = ApoPushUi(
        ApoPreviewDto(
            file = "Blessing 2 to Monarch MkIV.txt", usesFile = listOf("Speakers (Realtek Audio)"),
            keepsOwn = listOf(ApoOwnProfileDto("Headphones (FIIO KA15)", "KA15 reference.txt")),
            warnings = listOf("Keeping their own profile: Headphones (FIIO KA15) (KA15 reference.txt)."), firstTime = true,
        ),
        name = "Blessing 2 to Monarch MkIV",
        outputs = listOf(ApoOutputChoice("", "All other outputs"), ApoOutputChoice("{a}", "Speakers (Realtek Audio)")),
    )

    private val list = ApoOutputsUi(
        found = true, configDir = "C:\\Program Files\\EqualizerAPO\\config",
        assignments = listOf(
            ApoAssignmentDto("", "All other outputs", "Blessing 2 to Monarch MkIV.txt"),
            ApoAssignmentDto("{a}", "Headphones (FIIO KA15)", "KA15 reference.txt"),
            ApoAssignmentDto("{b}", "Speakers (a very long name of an old Bluetooth speaker in the kitchen)", "HD 650 to Harman.txt", false),
        ),
        message = "Removed. Equalizer APO's config.txt was updated.",
    )

    @Composable
    private fun Section(ui: ApoOutputsUi, chosen: String?) =
        SmPane(Modifier.padding(16.dp).width(640.dp), contentPadding = 20.dp, opaque = true) { ApoOutputsSection(ui, chosen, {}, {}, {}) }

    private val pictures: List<Pair<String, @Composable () -> Unit>> = listOf(
        "picker" to { ApoPushDialog(push, {}, {}, {}, {}) },
        "picker-error" to {
            ApoPushDialog(push.copy(preview = null, previewError = "Nothing would play peace.txt: every output SquigMatch can see has its own profile. Choose a single output instead."), {}, {}, {}, {})
        },
        "manager" to { Section(list, null) },
        "manager-gone" to { Section(ApoOutputsUi(found = false), "D:\\tools\\EqualizerAPO\\config") },
        "manager-empty" to { Section(ApoOutputsUi(found = true, configDir = "D:\\apo", hasConfig = false), "D:\\apo") },
        "remove" to { ApoRemoveDialog(list.copy(confirm = list.assignments[2]), {}, {}, {}) },
        "remove-admin" to {
            ApoRemoveDialog(list.copy(confirm = list.assignments[1], askAdmin = "There is no permission to write to Equalizer APO's folder, so nothing was changed. SquigMatch can do it as administrator: Windows will ask you first."), {}, {}, {})
        },
    )

    @Test
    fun renderThePickerAndManager() {
        val dir = outDir()
        for (mode in listOf(SmMode.Dark, SmMode.Black, SmMode.Light)) for (material in listOf(SmMaterial.Flat, SmMaterial.Glass)) {
            for ((name, content) in pictures) {
                val scene = ImageComposeScene(720, 620, Density(1f)) {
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
