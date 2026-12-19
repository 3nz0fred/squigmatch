package app.squigmatch.android

/**
 * Reads a data file bundled with the app by [name] ("styles.json", "themes.json"), as UTF-8 text.
 * Android: the app's assets (call [initBundledAssets] first). Desktop: a classpath resource.
 * Throws when the file is missing; callers decide how to degrade.
 */
expect fun readBundledText(name: String): String
