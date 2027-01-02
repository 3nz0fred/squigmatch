package app.squigmatch.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.apo.ApoOwnProfileDto
import app.squigmatch.shared.apo.ApoPreviewDto
import app.squigmatch.shared.apo.ApoPushDialog
import app.squigmatch.shared.apo.ApoPushUi
import app.squigmatch.shared.compare.SetsConfirm
import app.squigmatch.shared.compare.ui.CmpSetsConfirmDialog
import app.squigmatch.shared.device.HwBackupDto
import app.squigmatch.shared.device.HwPlanDto
import app.squigmatch.shared.device.SharedDeviceAsk
import app.squigmatch.shared.device.SharedDeviceOutcome
import app.squigmatch.shared.device.SharedPlanUi
import app.squigmatch.shared.device.ui.DeviceAskDialog
import app.squigmatch.shared.device.ui.DeviceOutcomeDialog
import app.squigmatch.shared.device.ui.DevicePlanDialog
import app.squigmatch.shared.device.ui.DeviceRestoreDialog
import app.squigmatch.shared.device.writeFailureOutcome
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The questions and warnings added for device writes, Equalizer APO, closing and saved sets. */
class SafetyDialogsRenderTest {
    private fun outDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val root = generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() } ?: start
        return File(root, ".design/overhaul/beta6").also { it.mkdirs() }
    }

    private val preview = ApoPreviewDto(
        file = "Blessing 2 to Monarch MkIV.txt",
        usesFile = listOf("Speakers (Realtek)", "Headphones (FiiO KA15)"),
        keepsOwn = listOf(ApoOwnProfileDto("Line out (Black Pearl)", "desk.txt")),
        notInstalled = listOf("HDMI (Monitor)"),
        warnings = listOf("This EQ can clip by up to 2.5 dB. Lower the preamp to avoid it."),
        firstTime = true,
    )

    private val dialogs: List<Pair<String, @Composable () -> Unit>> = listOf(
        "restore" to {
            DeviceRestoreDialog(
                SharedDeviceAsk.Restore(
                    "k", "FiiO KA15",
                    listOf(
                        HwBackupDto("a", 160, "USER1", "2026-12-22T14:02:00", "write", 10, -4.2, "10 bands, preamp -4.2 dB: 105 Hz +2.5, 6998 Hz -4, 11862 Hz +4.2"),
                        HwBackupDto("b", 161, "USER2", "2026-12-21T09:30:00", "restore", 5, -3.0, "5 bands, preamp -3 dB: 186 Hz -1.5, 2490 Hz +2.6"),
                        HwBackupDto("c", 160, "USER1", "2026-12-01T22:11:00", "write", 0, 0.0, "0 bands, preamp 0 dB"),
                    ),
                ),
                "2026-12-22T15:00:00", {}, {}, {},
            )
        },
        "partly-written" to {
            DeviceOutcomeDialog(
                SharedDeviceOutcome(
                    title = "USER1 on FiiO KA15 may be partly written",
                    verified = false,
                    detail = "Writing to the device failed. USER1 may be partly written.\nBackup saved: C:\\Example\\SquigMatch\\device-backups\\ka15-160-20261222-140211.json",
                    restorePath = "x",
                ),
                {},
            )
        },
        "write-preview" to {
            DevicePlanDialog(SharedPlanUi("IEM fit", HwPlanDto(exact = true,
                naming = app.squigmatch.shared.device.SlotNaming(8, "word", "Up to eight characters", "IEM")), 160, "USER1", "usb://ka15", "FiiO KA15"), "KA15", {}, {})
        },
        "unknown-result" to {
            DeviceOutcomeDialog(
                writeFailureOutcome("USER1", "FiiO KA15", "k", Engine.EngineLost("The engine stopped unexpectedly."), null), {},
            )
        },
        "reset" to { DeviceAskDialog(SharedDeviceAsk.Reset(160), "USER1", "FiiO KA15", {}, {}) },
        "apo-push" to { ApoPushDialog(ApoPushUi(preview.copy(needsOverwrite = true)), {}, {}, {}, {}) },
        "apo-replace" to { ApoPushDialog(ApoPushUi(preview, askReplace = true), {}, {}, {}, {}) },
        "close-wait" to { CloseWaitDialog("Writing to the FiiO KA15…", {}) },
        "close-wait-slow" to {
            CloseWaitDialog("Still writing to the FiiO KA15. The result is unknown until it answers; keep it connected.", {})
        },
        "close-anyway" to {
            CloseWaitDialog(
                "Still writing to the FiiO KA15. The result is unknown until it answers; keep it connected.", {},
                overdue = true, backup = true,
            )
        },
        "closing" to { CloseWaitDialog("", {}, closing = true) },
        "delete-set" to { CmpSetsConfirmDialog(SetsConfirm("Bass heads", deleteId = "a1"), {}, {}) },
        "replace-set" to { CmpSetsConfirmDialog(SetsConfirm("Bass heads", saveAs = "bass heads"), {}, {}) },
    )

    /** The device dialogs Android shows, on a narrow phone. */
    private val phone = listOf("restore", "partly-written", "unknown-result")

    @Test
    fun renderSafetyDialogs() {
        val dir = outDir()
        for ((look, mode, material) in listOf(
            Triple("dark-glass", SmMode.Dark, SmMaterial.Glass),
            Triple("light-flat", SmMode.Light, SmMaterial.Flat),
        )) {
            for ((name, content, narrow) in dialogs.map { Triple(it.first, it.second, false) } +
                dialogs.filter { it.first in phone }.map { Triple(it.first, it.second, true) }) {
                val scene = ImageComposeScene(if (narrow) 360 else 720, if (narrow) 740 else 620, Density(1f)) {
                    SmTheme(Appearance.spec("ocean"), mode, material, if (narrow) SmDensity.Phone else SmDensity.Desktop, DesktopFonts) {
                        SmBackdrop(blur = false, windowBacked = false) { content() }
                    }
                }
                try {
                    var t = 0L
                    repeat(12) { scene.render(t); t += 50_000_000L }
                    val out = File(dir, "${if (narrow) "phone-" else ""}$name-$look.png")
                    out.writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    assertTrue(out.length() > 5_000, "$name $look")
                } finally {
                    scene.close()
                }
            }
        }
    }
}
