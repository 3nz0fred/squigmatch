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
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import javax.swing.SwingUtilities

/** Shows one native file chooser and returns the chosen file, or null if cancelled. Called off the UI thread. */
fun interface FileChooser {
    fun chooseMany(title: String, extensions: List<String>): List<File> =
        listOfNotNull(choose(false, title, "", extensions))
    fun choose(save: Boolean, title: String, suggestedName: String, extensions: List<String>): File?
}

/** The Windows-native AWT [FileDialog], run on the event thread (the caller waits on a background thread). */
class AwtFileChooser(private val owner: () -> Frame? = { null }) : FileChooser {
    override fun chooseMany(title: String, extensions: List<String>): List<File> {
        var files = emptyList<File>()
        SwingUtilities.invokeAndWait {
            val dialog = FileDialog(owner(), title, FileDialog.LOAD)
            try {
                dialog.isMultipleMode = true
                dialog.setFilenameFilter { _, n -> extensions.any { n.lowercase().endsWith(".$it") } }
                dialog.isVisible = true
                files = dialog.files.toList()
            } finally { dialog.dispose() }
        }
        return files
    }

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
    override suspend fun openTexts(title: String, extensions: List<String>) = withContext(Dispatchers.IO) {
        var remaining = MAX_TEXT_BYTES * 4L
        chooser.chooseMany(title, normalizedExtensions(extensions)).map { file ->
            try {
                require(file.length() <= minOf(MAX_TEXT_BYTES.toLong(), remaining)) { "Import size limit reached" }
                val bytes = file.readBytes()
                remaining -= bytes.size
                OpenResult.Picked(PickedText(file.name, bytes.decodeToString()))
            } catch (e: Exception) { OpenResult.Failed("${file.name}: ${e.message}") }
        }
    }

    override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> =
        when (val r = open(title, extensions, MAX_TEXT_BYTES)) {
            is OpenResult.Picked -> OpenResult.Picked(PickedText(r.value.name, r.value.bytes.decodeToString()))
            OpenResult.Cancelled -> OpenResult.Cancelled
            is OpenResult.Failed -> r
        }

    override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = open(title, extensions, MAX_FILE_BYTES)

    /** A file over [limit] is refused unread: reading it could run out of memory, which nothing catches. */
    private suspend fun open(title: String, extensions: List<String>, limit: Long): OpenResult<PickedBytes> = withContext(Dispatchers.IO) {
        val f = chooser.choose(false, title, "", normalizedExtensions(extensions)) ?: return@withContext OpenResult.Cancelled
        if (f.length() > limit) return@withContext OpenResult.Failed("${f.name} is too large to import.")
        try { OpenResult.Picked(PickedBytes(f.name, f.readBytes())) }
        catch (e: Exception) { OpenResult.Failed(e.message ?: "Could not read ${f.name}.") }
    }

    override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult =
        saveBytes(suggestedName, text.encodeToByteArray(), extensions)

    override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult = withContext(Dispatchers.IO) {
        val f = chooser.choose(true, "Save", suggestedName, normalizedExtensions(extensions)) ?: return@withContext SaveResult.Cancelled
        try { writeWhole(f, bytes); SaveResult.Saved }
        catch (e: Exception) { SaveResult.Failed(whyNotSaved(f, e)) }
    }
}

private const val MAX_TEXT_BYTES = 32L * 1024 * 1024
private const val MAX_FILE_BYTES = 256L * 1024 * 1024

/** The Java file exceptions say only which path, and here that is the temporary file's. */
private fun whyNotSaved(file: File, e: Exception): String = when (e) {
    is AccessDeniedException -> "Windows did not allow writing ${file.name}. It may be read-only or open in another program."
    is NoSuchFileException -> "The folder for ${file.name} could not be found."
    is FileSystemException -> "${file.name}: ${e.reason ?: "it could not be written."}"
    else -> e.message ?: "Could not write ${file.name}."
}

/**
 * Writes beside [file] and then takes its place, so a save that fails leaves what was there. ATOMIC_MOVE replaces in one
 * step; a plain replacing move deletes the old file before it renames the new one.
 */
private fun writeWhole(file: File, bytes: ByteArray) {
    val tmp = Files.createTempFile(file.absoluteFile.parentFile.toPath(), ".squigmatch", ".tmp")
    try {
        Files.write(tmp, bytes)
        Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(tmp)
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
