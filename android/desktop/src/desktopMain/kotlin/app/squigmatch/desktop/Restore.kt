package app.squigmatch.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

private const val PENDING = ".restore-pending"
private const val APPLYING = ".restore-applying"

internal fun pendingRestore(home: File) = File(home, PENDING).isDirectory

internal fun plainFolder(dir: File) = Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) &&
    dir.toPath().toRealPath() == dir.parentFile.toPath().toRealPath().resolve(dir.name)

internal fun restoreChoices(home: File): List<File> {
    val root = File(home, "backups")
    if (!plainFolder(root)) return emptyList()
    return root.listFiles().orEmpty().filter {
        !it.name.startsWith(".") && plainFolder(it) && userFiles(it).isNotEmpty()
    }.sortedByDescending { it.lastModified() }
}

private fun checkedFiles(dir: File): List<File> {
    require(plainFolder(dir))
    val slots = File(dir, "device-slots")
    require(!Files.exists(slots.toPath(), NOFOLLOW_LINKS) || plainFolder(slots))
    val files = userFiles(dir)
    require(files.isNotEmpty())
    // Older backups and restores queued by earlier previews have no inventory.
    val mark = File(dir, INVENTORY)
    if (!Files.notExists(mark.toPath(), NOFOLLOW_LINKS)) {
        require(Files.isRegularFile(mark.toPath(), NOFOLLOW_LINKS))
        require(mark.readText() == inventory(dir, files))
    }
    for (file in files) {
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        val json = Json.parseToJsonElement(file.readText())
        require(json is JsonObject || json is JsonArray)
    }
    return files
}

/** Freeze the chosen files now so rotating the oldest backup cannot remove the restore source. */
internal fun queueRestore(home: File, source: File) {
    require(source in restoreChoices(home))
    val pending = File(home, PENDING)
    require(!pending.exists())
    val temp = Files.createTempDirectory(home.toPath(), ".restore-").toFile()
    try {
        val files = checkedFiles(source)
        for (file in files) copyFile(file, File(temp, file.relativeTo(source).path))
        File(temp, INVENTORY).writeText(inventory(source, files))
        Files.move(temp.toPath(), pending.toPath(), ATOMIC_MOVE)
    } finally {
        temp.deleteRecursively()
    }
}

private fun discard(dir: File) {
    val done = Files.createTempDirectory(dir.parentFile.toPath(), ".finished-")
    try {
        Files.move(dir.toPath(), done.resolve("files"), ATOMIC_MOVE)
    } finally {
        done.toFile().deleteRecursively()
    }
}

internal fun cancelRestore(home: File) = discard(File(home, PENDING))

/** Called under the home lock before settings or the worker start. After an interruption, repeat
 * the same replacements before opening the app. Never back up a half-restored folder. */
internal fun applyRestore(home: File, version: String, say: (String) -> Unit): Boolean {
    val pending = File(home, PENDING)
    val applying = File(home, APPLYING)
    if (!pending.exists() && !applying.exists()) return true
    try {
        if (!applying.exists()) {
            checkedFiles(pending)
            // A listing failure must never be mistaken for an empty home when making the safety copy.
            require(home.listFiles() != null)
            val slots = File(home, "device-slots")
            if (slots.isDirectory) require(plainFolder(slots) && slots.listFiles() != null)
            backUp(home, "before-restore-$version")
            Files.move(pending.toPath(), applying.toPath(), ATOMIC_MOVE)
        }
        val files = checkedFiles(applying)
        for (file in files) {
            val dest = File(home, file.relativeTo(applying).path)
            if (dest.parentFile != home && dest.parentFile.exists()) require(plainFolder(dest.parentFile))
            copyFile(file, dest)
        }
        discard(applying)
    } catch (e: Exception) {
        if (applying.exists()) {
            say("Restore could not finish. Close other programs using the data folder and reopen SquigMatch to retry.")
            return false
        }
        say("The backup could not be prepared. Your files have not been replaced. Cancel the restore in Settings or retry next time.")
        return true
    }
    say("Backup restored. Files missing from the backup were left alone.")
    return true
}
