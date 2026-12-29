package app.squigmatch.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

/** Asks for Equalizer APO's config folder; null when cancelled. AWT's own file dialog can't choose a folder on Windows. */
internal suspend fun chooseApoFolder(current: String?): String? = withContext(Dispatchers.IO) {
    var picked: String? = null
    SwingUtilities.invokeAndWait {
        runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }   // only Swing dialogs use it
        val chooser = JFileChooser(current?.let(::File))
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.dialogTitle = "Choose Equalizer APO's config folder"
        if (chooser.showDialog(null, "Use this folder") == JFileChooser.APPROVE_OPTION) picked = chooser.selectedFile?.absolutePath
    }
    picked
}
