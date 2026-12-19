package app.squigmatch.shared.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import javax.swing.SwingUtilities

/** Shows one native file chooser and returns the chosen file, or null if cancelled. Called off the UI thread. */
fun interface FileChooser {
    fun choose(save: Boolean, title: String, suggestedName: String, extensions: List<String>): File?
}

/** The Windows-native AWT [FileDialog], run on the event thread (the caller waits on a background thread). */
class AwtFileChooser(private val owner: () -> Frame? = { null }) : FileChooser {
    override fun choose(save: Boolean, title: String, suggestedName: String, extensions: List<String>): File? {
        var picked: File? = null
        SwingUtilities.invokeAndWait {
            val dialog = FileDialog(owner(), title, if (save) FileDialog.SAVE else FileDialog.LOAD)
            if (save && suggestedName.isNotEmpty()) dialog.file = suggestedName
            if (extensions.isNotEmpty()) {
                dialog.setFilenameFilter { _, n -> extensions.any { n.lowercase().endsWith(".$it") } }
                if (save && suggestedName.isEmpty()) dialog.file = extensions.joinToString(";") { "*.$it" }
            }
            dialog.isVisible = true
            val name = dialog.file
            val dir = dialog.directory
            if (name != null && dir != null) picked = File(dir, name)
        }
        return picked
    }
}

/** Never blocks the caller: the chooser and the file reads and writes all run on the IO dispatcher. */
class DesktopFilePicker(private val chooser: FileChooser = AwtFileChooser()) : FilePicker {
    override suspend fun openText(title: String, extensions: List<String>): PickedText? =
        openBytes(title, extensions)?.let { PickedText(it.name, it.bytes.decodeToString()) }

    override suspend fun openBytes(title: String, extensions: List<String>): PickedBytes? = withContext(Dispatchers.IO) {
        val f = chooser.choose(false, title, "", normalizedExtensions(extensions)) ?: return@withContext null
        runCatching { PickedBytes(f.name, f.readBytes()) }.getOrNull()
    }

    override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): Boolean =
        saveBytes(suggestedName, text.encodeToByteArray(), extensions)

    override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): Boolean = withContext(Dispatchers.IO) {
        val f = chooser.choose(true, "Save", suggestedName, normalizedExtensions(extensions)) ?: return@withContext false
        runCatching { f.writeBytes(bytes) }.isSuccess
    }
}

class DesktopClipboard(
    private val clipboard: () -> java.awt.datatransfer.Clipboard = { Toolkit.getDefaultToolkit().systemClipboard },
) : Clipboard {
    override fun copyText(label: String, text: String) {
        clipboard().setContents(StringSelection(text), null)
    }

    override fun readText(): String? = runCatching {
        val c = clipboard()
        if (c.isDataFlavorAvailable(DataFlavor.stringFlavor)) c.getData(DataFlavor.stringFlavor) as? String else null
    }.getOrNull()
}

/** There is no share sheet on Windows: sharing copies, and the UI shows a tooltip saying so. */
class DesktopSharer(private val clipboard: Clipboard) : Sharer {
    override fun shareText(title: String, text: String): ShareOutcome =
        runCatching { clipboard.copyText(title, text); ShareOutcome.CopiedInstead }.getOrDefault(ShareOutcome.Failed)
}

class DesktopUrlOpener(
    private val browse: (URI) -> Unit = { uri ->
        if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) error("no desktop")
        Desktop.getDesktop().browse(uri)
    },
) : UrlOpener {
    override fun open(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty()) return false
        return runCatching { browse(uri) }.isSuccess
    }
}

/** The services for the desktop app, with settings in [settingsFile] (settings.json in the app's home directory). */
fun desktopPlatformServices(settingsFile: File, owner: () -> Frame? = { null }): PlatformServices {
    val clipboard = DesktopClipboard()
    return PlatformServices(
        settings = DesktopSettingsFiles(settingsFile),
        files = DesktopFilePicker(AwtFileChooser(owner)),
        clipboard = clipboard,
        sharer = DesktopSharer(clipboard),
        urls = DesktopUrlOpener(),
    )
}
