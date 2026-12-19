package app.squigmatch.android.ui.theme

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A colour theme: a seed colour (and optional secondary and tertiary seeds) plus how it is drawn. [id] is set for a
 * built-in preset; [legacy] marks the app's original colours (the Default preset), which is drawn from the
 * hand-made scheme in Theme.kt rather than generated. Same fields as the PC app's themes.
 */
data class ThemeSpec(
    val name: String,
    val seed: String,
    val secondary: String? = null,
    val tertiary: String? = null,
    val contrast: String = "standard",      // standard | medium | high
    val mode: String = "system",            // system | light | dark
    val trueBlack: Boolean = false,
    val variant: String = "standard",       // standard | colourful | mono
    val id: String? = null,
    val legacy: Boolean = false,
    /** A preset's colourfulness (0-3) from themes.json, or the level a custom theme was saved with on purpose (Make your own); null when a custom theme derives it (see [colourfulness]). */
    val level: Int? = null,
) {
    /** How colourful the theme is, 0-3 (it only caps the Glass wash): the preset's value, else 1, or 3 for a colourful custom theme. */
    val colourfulness: Int get() = level ?: if (variant == "colourful") 3 else 1

    /** Number of colourfulness dots shown in the gallery (1-4). */
    val dots: Int get() = colourfulness + 1

    fun toJson(): JsonObject = JsonObject(buildMap {
        put("name", JsonPrimitive(name)); put("seed", JsonPrimitive(seed))
        secondary?.let { put("secondary", JsonPrimitive(it)) }
        tertiary?.let { put("tertiary", JsonPrimitive(it)) }
        put("contrast", JsonPrimitive(contrast)); put("mode", JsonPrimitive(mode))
        put("trueBlack", JsonPrimitive(trueBlack)); put("variant", JsonPrimitive(variant))
        level?.let { put("colourfulness", JsonPrimitive(it)) }
    })
}

object ThemeSpecs {
    private val HEX = Regex("^#[0-9a-fA-F]{6}$")
    val MODES = listOf("system", "light", "dark")
    val VARIANTS = listOf("standard", "colourful", "mono")
    const val MAX_NAME = 40

    fun cleanHex(value: String?): String? = value?.takeIf { HEX.matches(it) }?.uppercase()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** A spec from untrusted JSON, or null when it has no usable seed or name. Other bad fields take their defaults. */
    fun clean(raw: JsonElement?): ThemeSpec? {
        val o = raw as? JsonObject ?: return null
        val seed = cleanHex(o.str("seed")) ?: return null
        val name = o.str("name")?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() } ?: return null
        return ThemeSpec(
            name = name, seed = seed,
            secondary = cleanHex(o.str("secondary")), tertiary = cleanHex(o.str("tertiary")),
            contrast = o.str("contrast")?.takeIf { it in Tonal.CONTRASTS } ?: "standard",
            mode = o.str("mode")?.takeIf { it in MODES } ?: "system",
            trueBlack = (o["trueBlack"] as? JsonPrimitive)?.booleanOrNull == true,
            variant = o.str("variant")?.takeIf { it in VARIANTS } ?: "standard",
            id = o.str("id")?.takeIf { it.isNotEmpty() }?.take(40),
            legacy = (o["legacy"] as? JsonPrimitive)?.booleanOrNull == true,
            level = (o["colourfulness"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 0..3 },
        )
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** The built-in presets from the shared themes.json text. Anything unreadable gives an empty list. */
    fun presets(text: String): List<ThemeSpec> = try {
        val root = json.parseToJsonElement(text) as JsonObject
        (root["presets"] as? JsonArray).orEmpty().mapNotNull { item ->
            clean(item)
        }.filter { it.id != null }
    } catch (e: Exception) {
        emptyList()
    }

    /** Which base the spec is drawn in, given the app's own light/dark/black choice ("system" follows the device). */
    fun resolveDark(spec: ThemeSpec?, appTheme: String, systemDark: Boolean): Boolean = when (spec?.mode) {
        "light" -> false
        "dark" -> true
        else -> when (appTheme) { "light" -> false; "dark", "black" -> true; else -> systemDark }
    }

    fun resolveBlack(spec: ThemeSpec?, appTheme: String, dark: Boolean): Boolean =
        dark && (appTheme == "black" || spec?.trueBlack == true)
}
