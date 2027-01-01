package app.squigmatch.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The format of the data folder as a whole. Raise it only when an older version could misread or damage a file that
 * this version writes: older versions then refuse the folder. New files and new optional fields don't need it.
 */
const val DATA_FORMAT = 1

private const val MARK = "data-folder.json"
private const val BACKUPS = "backups"
private const val KEPT_BACKUPS = 3

/** The data folder, the trial version's folder when its data may be offered for copying, and the Qt app's when its settings may be imported. */
data class DataFolder(val dir: File, val trial: File? = null, val qt: File? = null)

/**
 * `-Dsquigmatch.home`, then `SQUIGMATCH_HOME`, then the installed app's own folder. The Qt app's folder is not shared:
 * 9.1.x saves some files without a lock. A development run ([packaged] false) gets a folder under [temp].
 */
fun chooseDataFolder(property: String?, env: String?, packaged: Boolean, appData: String?, userHome: String, temp: String): DataFolder {
    property?.takeIf { it.isNotBlank() }?.let { return DataFolder(File(it)) }
    env?.takeIf { it.isNotBlank() }?.let { return DataFolder(File(it)) }
    if (!packaged) return DataFolder(File(temp, "SquigMatch-dev"))
    val parent = File(appData?.takeIf { it.isNotBlank() } ?: userHome)
    return DataFolder(File(parent, "SquigMatch"), File(parent, "SquigMatch-desktop-trial"), File(userHome, ".squigmatch"))
}

fun dataFolder(): DataFolder = chooseDataFolder(
    System.getProperty("squigmatch.home"), System.getenv("SQUIGMATCH_HOME"),
    System.getProperty("jpackage.app-path") != null,     // set by the packaged app's launcher
    System.getenv("APPDATA"), System.getProperty("user.home"), System.getProperty("java.io.tmpdir"),
).also { it.dir.mkdirs() }      // an unusable folder is reported by openHome

private class Mark(val format: Int, val app: String)

/** Null when there is no readable mark in the file; [NoSuchFileException] when there is no file. */
private fun readMark(file: File): Mark? {
    val text = String(Files.readAllBytes(file.toPath()))
    val root = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return null
    val format = (root["format"] as? JsonPrimitive)?.intOrNull ?: return null
    return Mark(format, (root["app"] as? JsonPrimitive)?.contentOrNull.orEmpty())
}

/** The small files that hold the user's own data; downloads and device backups (never rewritten) are left out. */
internal fun userFiles(home: File): List<File> =
    home.listFiles().orEmpty().filter { f ->
        f.isFile && f.extension == "json" && f.name != MARK &&
            listOf("index_", "target_curves_", "device-catalogue").none { f.name.startsWith(it) }
    } + File(home, "device-slots").listFiles().orEmpty().filter { it.isFile && it.extension == "json" }

/** Copies through a temporary name, so that a copy that stops halfway never looks finished. */
internal fun copyFile(from: File, to: File) {
    Files.createDirectories(to.parentFile.toPath())
    val part = File(to.parentFile, ".${to.name}.part").toPath()
    try {
        Files.copy(from.toPath(), part, REPLACE_EXISTING)
        Files.move(part, to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(part)
    }
}

internal const val INVENTORY = ".squigmatch-backup"

internal fun inventory(root: File, files: List<File>) =
    JsonArray(files.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().map { JsonPrimitive(it) }).toString()

/** Leave unmarked legacy backups available for restore. Never recursively delete a folder
 * just because it happens to be under backups, or follow links into another folder. */
private fun rotateBackups(root: File, newest: File) {
    val previous = root.listFiles().orEmpty().filter {
        it != newest && !it.name.startsWith(".") && plainFolder(it) &&
            Files.isRegularFile(File(it, INVENTORY).toPath(), NOFOLLOW_LINKS)
    }.sortedByDescending { it.lastModified() }
    for (dir in previous.drop(KEPT_BACKUPS - 1)) {
        val mark = File(dir, INVENTORY)
        val slots = File(dir, "device-slots")
        val entries = dir.listFiles()?.toList() ?: continue
        val nested = if (slots in entries) {
            if (!plainFolder(slots)) continue
            slots.listFiles()?.toList() ?: continue
        } else emptyList()
        val files = entries.filter { it != mark && it != slots } + nested
        if (files.any { it.extension != "json" || !Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }) continue
        if (mark.readText() != inventory(dir, files)) continue
        files.forEach { it.delete() }
        if (slots in entries) slots.delete()
        if (dir.listFiles()?.singleOrNull() == mark && mark.delete()) dir.delete()
    }
}

internal fun backUp(home: File, version: String) {
    val files = userFiles(home)
    if (files.isEmpty()) return
    val all = File(home, BACKUPS)
    // the version comes from a file: it may only become a plain folder name
    val name = version.replace(Regex("[^A-Za-z0-9.-]"), "-").trim('.', '-').take(40).ifEmpty { "unknown" }
    // a second copy of one version gets a new name: the earlier one may be the good one
    val target = generateSequence(1) { it + 1 }.map { File(all, if (it == 1) name else "$name-$it") }.first { !it.exists() }
    Files.createDirectories(all.toPath())
    if (!plainFolder(all)) throw IOException("Invalid backup folder")
    val part = Files.createTempDirectory(all.toPath(), ".part-").toFile()
    try {
        files.forEach { copyFile(it, File(part, it.relativeTo(home).path)) }
        File(part, INVENTORY).writeText(inventory(home, files))
        Files.move(part.toPath(), target.toPath())
    } finally {
        part.deleteRecursively()
    }
    target.setLastModified(System.currentTimeMillis())
    try {
        rotateBackups(all, target)
    } catch (_: IOException) {
        // The new copy is complete. A busy older backup can wait for the next rotation.
        System.err.println("[desktop] could not rotate older backups")
    }
}

/** Copy trial data without inheriting its queued restores, partial copies or staged updates. */
private fun copyTrial(trial: File, home: File) {
    trial.walkTopDown().onEnter { dir ->
        if (dir == trial) true else {
            val dest = File(home, dir.relativeTo(trial).path)
            !dir.name.startsWith(".") && !dir.name.equals("updates", ignoreCase = true) &&
                plainFolder(dir) && (!Files.exists(dest.toPath(), NOFOLLOW_LINKS) || plainFolder(dest))
        }
    }.onFail { _, e -> throw e }.filter { Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }.forEach { f ->
        val to = File(home, f.relativeTo(trial).path)
        val passing = f.extension in setOf("lock", "tmp", "part") || f.name == "window.show" || f.name == MARK
        if (!passing && !to.exists()) copyFile(f, to)
    }
}

/**
 * Makes [home] ready for version [app] before anything else opens it; the caller holds its window lock. False when
 * this launch must end: a newer version wrote the folder in a format this one doesn't know, or it can't be read.
 *
 * After another version (older or newer) used the folder, the user's files are first copied to backups/<that version>.
 */
fun prepareDataFolder(home: File, app: String, trial: File?, say: (String) -> Unit, ask: (String) -> Boolean): Boolean {
    val file = File(home, MARK)
    var isNew = false
    val mark = try {
        readMark(file)
    } catch (e: NoSuchFileException) {
        isNew = true
        null
    } catch (e: IOException) {
        say("SquigMatch can't read its data folder ${home.path}. Nothing was changed. Try again.")
        return false
    }
    if (mark != null && mark.format > DATA_FORMAT) {
        val by = if (mark.app.isBlank()) "a newer version" else "a newer version (${mark.app})"
        say("Your SquigMatch data was saved by $by, and this version ($app) can't use it safely. Nothing was changed. Install the newer version again to continue.")
        return false
    }
    if (!applyRestore(home, mark?.app ?: app, say)) return false
    if (mark != null && mark.app == app && mark.format == DATA_FORMAT) return true
    try {
        backUp(home, mark?.app ?: "unknown")
    } catch (e: IOException) {      // the format is one we can use, so go on; the next start tries again
        System.err.println("[desktop] no copy of the data was made: ${e.javaClass.simpleName}")
        return true
    }
    if (isNew && trial != null && trial.isDirectory && userFiles(trial).isNotEmpty() &&
        ask("SquigMatch found data from the trial version. Copy it to this version? The trial's own data stays as it is.")
    ) {
        try {
            copyTrial(trial, home)
        } catch (e: IOException) {
            say("Not all of the trial version's data could be copied. SquigMatch will offer it again at the next start.")
            return true
        }
    }
    try {
        val text = JsonObject(mapOf("format" to JsonPrimitive(DATA_FORMAT), "app" to JsonPrimitive(app))).toString()
        val part = File(home, ".$MARK.part")
        part.writeText(text)
        Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (e: IOException) {
        System.err.println("[desktop] the data folder could not be marked: ${e.javaClass.simpleName}")
    }
    return true
}
