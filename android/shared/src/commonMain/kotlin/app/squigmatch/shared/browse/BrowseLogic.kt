package app.squigmatch.shared.browse


import app.squigmatch.shared.Engine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The library browser (the PC app's library window): what the filters are, what a row is, and how a row is picked.
// The engine does the filtering and sorting (bridge.browse); this is the data on the phone's side of it.

/** Where the browser looks: the whole index, or the saved lists. Values are the bridge's `scope`s. */
object BrowseScope {
    const val ALL = "all"
    const val OWNED = "owned"
    const val FAVOURITES = "favourites"
    val ALL_SCOPES = listOf(ALL, OWNED, FAVOURITES)
}

/** The sort columns the bridge knows, with their labels (clicking a column header on the PC). */
val BROWSE_SORTS = listOf(
    "model" to "Model", "brand" to "Brand", "reviewer" to "Reviewer", "rig" to "Rig",
    "variant" to "Variant", "fav" to "Favourites first", "mine" to "Mine first",
)

/** The filters of the browser, as the PC library window has them. */
data class BrowseFilters(
    val scope: String = BrowseScope.ALL,
    val text: String = "",
    val brand: String = "",
    val tips: String = "",
    val nozzle: String = "",
    val rig: String = "",
    val variantsOnly: Boolean = false,
    val sort: String = "model",
    val desc: Boolean = false,
) {
    /** How many filters are on (scope and sort are not filters). */
    val activeCount: Int
        get() = listOf(text.isNotBlank(), brand.isNotBlank(), tips.isNotBlank(), nozzle.isNotBlank(),
            rig.isNotBlank(), variantsOnly).count { it }

    /** "Clear filters": every filter off; the scope and the sort stay (as on the PC). */
    fun cleared() = copy(text = "", brand = "", tips = "", nozzle = "", rig = "", variantsOnly = false)

    fun toJson(limit: Int? = null, offset: Int = 0): JsonObject = buildJsonObject {
        put("scope", scope); put("text", text.trim()); put("brand", brand); put("tips", tips.trim())
        put("nozzle", nozzle.trim()); put("rig", rig); put("variants_only", variantsOnly)
        put("sort", sort); put("desc", desc)
        if (offset > 0) put("offset", JsonPrimitive(offset))
        if (limit != null) put("limit", JsonPrimitive(limit))
    }
}

/** One row of the browser: a whole model ("3 variants"), one variant, or a saved item. */
@Serializable
data class BrowseRow(
    val label: String,
    val model: String = "",
    val brand: String = "",
    val reviewer: String = "",
    val rig: String = "",
    @SerialName("variant_label") val variantLabel: String = "",
    val whole: Boolean = false,
    val curve: Boolean = false,
    val local: Boolean = false,
    val fav: Boolean = false,
    val mine: Boolean = false,
    /** What `load` takes (index rows) ... */
    val id: Int = -1,
    val variant: Int = 0,
    val variants: Int = 1,
    /** ... or what `load_saved` takes (saved rows). */
    @SerialName("saved_id") val savedId: Int = -1,
) {
    val isSaved: Boolean get() = savedId >= 0
}

@Serializable
data class BrowseResult(val total: Int = 0, val matched: Int = 0, val rows: List<BrowseRow> = emptyList()) {
    /** "Showing 300 of 1,234" / "No matches", worded as the PC window's count label. */
    fun countText(): String = when {
        total == 0 -> "Nothing here yet"
        matched == 0 -> "No matches of ${"%,d".format(total)}"
        rows.size < matched -> "Showing ${"%,d".format(rows.size)} of ${"%,d".format(matched)} matches (narrow the filters to see the rest)"
        else -> "Showing ${"%,d".format(matched)} of ${"%,d".format(total)}"
    }
}

/** The rigs a kind's filter offers (PC library window): IEMs 711 / 5128; headphones 5128 or other ("hp"). */
fun browseRigs(kind: String): List<String> = if (kind == "headphone") listOf("5128", "hp") else listOf("711", "5128")

fun parseBrowseResult(text: String): BrowseResult = Engine.json.decodeFromString(text)
