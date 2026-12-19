package app.squigmatch.shared.platform

/** A [SettingsStore] kept in memory: for tests, previews and screenshots (nothing is saved). */
class InMemorySettingsStore(private val values: MutableMap<String, Any> = HashMap()) : SettingsStore {
    private inline fun <reified T> get(key: String): T? = synchronized(values) { values[key] as? T }
    private fun put(key: String, value: Any?) = synchronized(values) { if (value == null) values.remove(key) else values[key] = value; Unit }

    override fun contains(key: String) = synchronized(values) { key in values }
    override fun getString(key: String): String? = get(key)
    override fun getBoolean(key: String): Boolean? = get(key)
    override fun getInt(key: String): Int? = get(key)
    override fun getLong(key: String): Long? = get(key)
    override fun getFloat(key: String): Float? = get(key)
    override fun putString(key: String, value: String?) = put(key, value)
    override fun putBoolean(key: String, value: Boolean?) = put(key, value)
    override fun putInt(key: String, value: Int?) = put(key, value)
    override fun putLong(key: String, value: Long?) = put(key, value)
    override fun putFloat(key: String, value: Float?) = put(key, value)
    override fun remove(key: String) = put(key, null)
}

/**
 * Platform services that touch nothing: settings live in memory, the file picker always cancels, the clipboard keeps its
 * text in memory, the share sheet copies to that clipboard and URLs do not open. For tests, previews and screenshots.
 */
fun inMemoryPlatformServices(): PlatformServices {
    val stores = HashMap<String, InMemorySettingsStore>()
    val clip = object : Clipboard {
        private var text: String? = null
        override fun copyText(label: String, text: String) { this.text = text }
        override fun readText(): String? = text
    }
    return PlatformServices(
        settings = SettingsFiles { name -> synchronized(stores) { stores.getOrPut(name) { InMemorySettingsStore() } } },
        files = object : FilePicker {
            override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> = OpenResult.Cancelled
            override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = OpenResult.Cancelled
            override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult = SaveResult.Cancelled
            override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult = SaveResult.Cancelled
        },
        clipboard = clip,
        sharer = object : Sharer {
            override fun shareText(title: String, text: String): ShareOutcome { clip.copyText(title, text); return ShareOutcome.CopiedInstead }
        },
        urls = object : UrlOpener { override fun open(url: String) = false },
    )
}
