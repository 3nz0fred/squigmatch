package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.device.SharedDeviceOutcome
import app.squigmatch.shared.device.ui.DeviceOutcomeDialog
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** In the "may be partly written" dialog, Restore is the main button: last in the row, after Done. */
class OutcomeButtonsTest {
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test fun restoreComesAfterDone() {
        val scene = ImageComposeScene(720, 620, Density(1f)) {
            SmTheme(Appearance.spec("ocean"), SmMode.Dark, SmMaterial.Flat, SmDensity.Desktop, DesktopFonts) {
                DeviceOutcomeDialog(SharedDeviceOutcome("USER1 may be partly written", false, restorePath = "b"), {})
            }
        }
        try {
            repeat(8) { scene.render(it * 50_000_000L) }
            val nodes = mutableListOf<SemanticsNode>()
            fun walk(n: SemanticsNode) { nodes += n; n.children.forEach(::walk) }
            val owners: Collection<SemanticsOwner> = scene.semanticsOwners
            owners.forEach { walk(it.unmergedRootSemanticsNode) }
            fun left(text: String) = nodes.first { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }.boundsInWindow.left
            assertTrue(left("Done") < left("Restore"), "Done ${left("Done")}, Restore ${left("Restore")}")
        } finally {
            scene.close()
        }
    }
}
