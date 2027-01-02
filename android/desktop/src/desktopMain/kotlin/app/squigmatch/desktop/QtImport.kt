package app.squigmatch.desktop

import androidx.compose.ui.graphics.Color
import app.squigmatch.shared.chart.ChartColorStore
import app.squigmatch.shared.chart.SeriesKey
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.Limits
import app.squigmatch.shared.Prefs
import app.squigmatch.shared.eq.EDITOR_STORE
import app.squigmatch.shared.eq.EQ_BAND_TYPES
import app.squigmatch.shared.eq.putEditorEq
import app.squigmatch.shared.match.FitRanges
import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.ThemeLibrary
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.ThemeStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

private const val STORE = "qt_import"
private const val DONE = "done"

private class Bad : Exception()

private fun JsonObject.value(key: String): JsonPrimitive? = when (val v = this[key]) {
    null, JsonNull -> null
    is JsonPrimitive -> v
    else -> throw Bad()
}
private fun JsonObject.obj(key: String): JsonObject? = when (val v = this[key]) {
    null, JsonNull -> null
    is JsonObject -> v
    else -> throw Bad()
}
private fun JsonObject.str(key: String): String? = value(key)?.let { if (it.isString) it.content else throw Bad() }
private fun JsonObject.bool(key: String): Boolean? = value(key)?.let { (if (it.isString) null else it.booleanOrNull) ?: throw Bad() }
private fun JsonObject.num(key: String): Double? = value(key)?.let { (if (it.isString) null else it.doubleOrNull)?.takeIf(Double::isFinite) ?: throw Bad() }
private fun JsonObject.bands(): Int? = value("bands")?.let {
    (if (it.isString) null else it.intOrNull)?.takeIf { n -> n in FitRanges.MIN_BANDS..FitRanges.MAX_BANDS } ?: throw Bad()
}
/** One value on its own: a bad one is left out, and the others still count. */
private fun <T> orNull(read: () -> T?): T? = try { read() } catch (e: Bad) { null }

/** A profile of the Qt app (workspace.settings_snapshot). [Bad] when any part of it is damaged: half a profile is not the user's. */
private fun profile(id: Long, name: String, o: JsonObject): Profile {
    val switches = o.obj("switches")
    val base = Limits()
    return Profile(
        id = id, name = name, bands = o.bands() ?: 10, device = o.str("device").orEmpty(),
        maxOut = o.bool("max_out") ?: false, shelves = switches?.bool("shelves") ?: true, layer = o.bool("layered") ?: true,
        prefs = o.obj("prefs")?.let { Prefs(it.num("tilt") ?: 0.0, it.num("bass") ?: 0.0, it.num("treble") ?: 0.0, it.num("eargain") ?: 0.0) } ?: Prefs(),
        limits = o.obj("limits")?.let {
            Limits(
                it.num("min") ?: base.min, it.num("max") ?: base.max, it.num("boost") ?: base.boost, it.num("cut") ?: base.cut,
                it.num("q") ?: base.q, it.num("rolloff") ?: base.rolloff, it.num("cap") ?: base.cap,
            )
        },
        smoothing = switches?.bool("smooth"), agreement = switches?.bool("agree"),
        targetCurve = o.obj("target_curve")?.let { c ->
            c.str("name")?.takeIf { it.isNotBlank() }?.let {
                CurveRef(it, c.str("reviewer").orEmpty(), c.str("rig").orEmpty(), c.str("base_url").orEmpty(), c.str("url").orEmpty())
            }
        },
    )
}

/** The EQ left in the Qt editor (manual_eq.ManualEq.to_dict); even a flat EQ can be a custom layout. [Bad] when any part is damaged. */
private fun openEq(o: JsonObject): EqDocument? {
    val bands = (o["bands"] as? JsonArray ?: throw Bad()).map { b ->
        val band = b as? JsonObject ?: throw Bad()
        EqBandDto(
            band.str("type")?.takeIf { it in EQ_BAND_TYPES } ?: throw Bad(), band.num("fc") ?: throw Bad(),
            band.num("gain") ?: throw Bad(), band.num("q") ?: throw Bad(), band.bool("enabled") ?: true,
        )
    }
    val eq = EqDocument(o.num("preamp") ?: 0.0, bands)
    return eq.takeIf { it.preamp != 0.0 || bands.isNotEmpty() }
}

/** The settings and themes after the import, and what to say. */
private class Imported(val settings: AppSettings, val themes: List<ThemeSpec>, val eq: EqDocument?, val colours: Map<String, Color>, val message: String?)

/** [qt] (the Qt app's ui.json) brought into [now]: only what was never set here. [set]: whether a settings key was ever saved. */
private fun merge(qt: JsonObject, now: AppSettings, themes: List<ThemeSpec>, hasEq: Boolean, hasColours: Boolean, set: (String) -> Boolean, firstId: Long): Imported {
    val got = mutableListOf<String>()
    var skipped = 0
    fun section(key: String): JsonObject? = try { qt.obj(key) } catch (e: Bad) { skipped++; null }

    var next = now
    section("defaults")?.let { d ->
        val mine = now.defaults
        next = next.copy(defaults = Defaults(
            tab = mine.tab ?: orNull { d.str("tab") }?.takeIf { it == "iem" || it == "headphone" },
            smooth = mine.smooth ?: orNull { d.bool("smooth") },
            bands = mine.bands ?: orNull { d.bands() },
            device = mine.device ?: orNull { d.str("device") }?.takeIf { it.isNotBlank() },      // "" is Qt's "First in the list"
            maxOut = mine.maxOut ?: orNull { d.bool("max_out") },
            shelves = mine.shelves ?: orNull { d.bool("shelves") },
            layer = mine.layer,
        ))
        if (next.defaults != mine) got += "start-up defaults"
    }

    val names = now.profiles.mapTo(HashSet()) { it.name }
    var id = maxOf(firstId, (now.profiles.maxOfOrNull { it.id } ?: 0L) + 1)
    val profiles = section("profiles").orEmpty().mapNotNull { (key, v) ->
        val name = key.trim()
        if (name in names) return@mapNotNull null
        val p = if (name.isEmpty()) null else orNull { profile(id, name, v as? JsonObject ?: throw Bad()) }
        if (p == null) skipped++ else { id++; names += name }
        p
    }
    if (profiles.isNotEmpty()) {
        next = next.copy(profiles = now.profiles + profiles)
        got += if (profiles.size == 1) "1 profile" else "${profiles.size} profiles"
    }

    var all = themes
    val stored = HashMap<String, String>()      // the Qt name -> the name here
    section("custom_themes")?.forEach { (key, v) ->
        val spec = (v as? JsonObject)?.let { ThemeSpecs.clean(JsonObject(it + ("name" to JsonPrimitive(key)))) }?.copy(id = null, legacy = false)
        // a theme of that name here stays as it is; one an earlier, unfinished import added ("Name copy") is not added twice
        val same = spec?.let { s -> themes.firstOrNull { it.name.startsWith(s.name, ignoreCase = true) && it.copy(name = s.name) == s } }
        when {
            spec == null -> skipped++
            same != null -> stored[spec.name] = same.name
            else -> {
                val name = if (ThemeLibrary.nameTaken(all, spec.name)) ThemeLibrary.duplicateName(all, spec.name) else spec.name
                val more = ThemeLibrary.saveAs(all, name, spec, spec.level)
                if (more == null) skipped++ else { all = more; stored[spec.name] = name }
            }
        }
    }
    val added = all.size - themes.size
    if (added > 0) got += if (added == 1) "1 colour theme" else "$added colour themes"

    val mode = orNull { qt.str("theme") }?.takeIf { it in setOf("dark", "black", "light") }
    val material = orNull { qt.str("style") }?.takeIf { it in setOf("flat", "current", "glass") }
    val before = next
    if (!set("theme") && !set("style") && (mode != null || material != null)) {
        next = next.copy(theme = mode ?: "dark", style = if (material == "glass") "glass" else "current")
    }
    if (!now.themeChosen) {
        val wanted = orNull { qt.str("theme_id") }
        val chosen = when {
            wanted == null -> null
            wanted.isEmpty() -> "default"      // Qt's standard colours, shown as Slate
            wanted.startsWith(CUSTOM_PREFIX) -> stored[wanted.removePrefix(CUSTOM_PREFIX)]?.let { CUSTOM_PREFIX + it }
            else -> wanted.takeIf { w -> ThemeSpecs.presets(readBundledText("themes.json")).any { it.id == w } }
        }
        if (chosen != null) next = next.copy(themeId = chosen, themeChosen = true)
    }
    if (next != before) got += "your look"

    if (!set(SettingsRepository.KEY_SHOW_ALL_USB) && orNull { qt.bool("device_show_all_usb") } == true) {
        next = next.copy(showAllUsb = true)
        got += "USB list visibility"
    }

    val updates = next
    if (!set(SettingsRepository.KEY_CHANNEL)) orNull { qt.str("update_channel") }?.takeIf { it == "stable" || it == "beta" }?.let { next = next.copy(updateChannel = it) }
    if (!set(SettingsRepository.KEY_CHECK_START)) orNull { qt.bool("check_updates") }?.let { next = next.copy(checkUpdatesOnStart = it) }
    if (next != updates) got += "update settings"

    val eq = if (hasEq) null else try { qt.obj("manual_eq")?.let(::openEq) } catch (e: Bad) { skipped++; null }
    if (eq != null) got += "the EQ in the editor"

    val colours = mutableMapOf<String, Color>()
    if (!hasColours) section("graph_colours")?.let { graph ->
        val keys = mapOf("source" to SeriesKey.SOURCE, "target" to SeriesKey.TARGET, "post" to SeriesKey.POST,
            "eq" to SeriesKey.EQ, "error" to SeriesKey.ERROR)
        val rgb = Regex("#[0-9a-fA-F]{6}")
        for ((key, series) in keys) {
            if (key !in graph) continue
            val value = orNull { graph.str(key) }
            if (value == null || !rgb.matches(value)) skipped++
            else colours[series] = Color(0xFF000000.toInt() or value.substring(1).toInt(16))
        }
        if (colours.isNotEmpty()) got += "curve colours"
    }

    val message = buildList {
        if (got.isNotEmpty()) add("Copied from your earlier SquigMatch app: ${got.joinToString()}.")
        if (skipped > 0) add("$skipped saved ${if (skipped == 1) "item" else "items"} there could not be read and ${if (skipped == 1) "was" else "were"} left out.")
    }.joinToString(" ").ifEmpty { null }
    return Imported(next, all, eq, colours, message)
}

/**
 * Once: brings the Qt app's defaults, profiles, look, colour themes, update settings and the editor's EQ into the new app in [home], from
 * ui.json in [qtHome], which is only read. Runs before anything else uses the settings or the themes. What was already set
 * here stays. It counts as done only when everything is on the disk; until then the next start tries again.
 * Returns the line to show, or null when there is nothing to say.
 */
fun importQtSettings(qtHome: File, home: File, files: SettingsFiles, now: Long = System.currentTimeMillis()): String? {
    val mark = files.open(STORE)
    if (mark.getBoolean(DONE) == true) return null
    val settingsFile = File(home, "settings.json")
    val qt = try {
        // settings that can't be read look like none: importing then would replace the user's own
        if (settingsFile.exists()) Files.readAllBytes(settingsFile.toPath())
        String(Files.readAllBytes(File(qtHome, "ui.json").toPath())).removePrefix("\uFEFF")
    } catch (e: NoSuchFileException) {
        return null
    } catch (e: IOException) {
        System.err.println("[desktop] the Qt settings were not imported: ${e.javaClass.simpleName}")
        return null
    }
    val root = runCatching { Json.parseToJsonElement(qt) as JsonObject }.getOrNull()
    if (root == null) {
        runCatching { mark.putBoolean(DONE, true) }
        return "The settings of your earlier SquigMatch app could not be read, so they were not copied."
    }
    val themeStore = ThemeStore(File(home, "themes.json"))
    val themes = themeStore.load().themes
    if (themeStore.unread) return null
    val repo = files.appSettings()
    val store = files.open(SettingsRepository.PREFS)
    val editor = files.open(EDITOR_STORE)
    fun saved() = SettingsRepository(DesktopSettingsFiles(settingsFile).open(SettingsRepository.PREFS)).settings.value
    if (saved() != repo.settings.value) return null      // the app started without the user's settings: not now
    val chart = ChartColorStore(files.open(ChartColorStore.FILE))
    val result = merge(root, repo.settings.value, themes, editor.contains("state"), chart.hasSavedChoice, store::contains, now)
    val notSaved = "The settings of your earlier SquigMatch app could not be saved here. SquigMatch will try again at the next start."
    if (result.themes != themes && !themeStore.save(result.themes)) return notSaved
    if (result.eq != null && runCatching { putEditorEq(editor, result.eq, "EQ from the earlier app") }.isFailure) return notSaved
    if (runCatching { chart.importIfUnset(result.colours) }.isFailure) return notSaved
    repo.update { result.settings }
    repo.flush()
    if (saved() != result.settings || runCatching { mark.putBoolean(DONE, true) }.isFailure) return notSaved
    return result.message
}
