package app.squigmatch.android

private object BundledResources

actual fun readBundledText(name: String): String {
    val stream = BundledResources::class.java.classLoader.getResourceAsStream(name)
        ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(name)
        ?: error("bundled resource $name not found on the classpath")
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}
