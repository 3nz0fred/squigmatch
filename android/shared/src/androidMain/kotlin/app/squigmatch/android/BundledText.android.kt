package app.squigmatch.android

import android.content.Context
import android.content.res.AssetManager

private var assets: AssetManager? = null

/** Gives [readBundledText] the app's assets. Cheap and safe to call repeatedly. */
fun initBundledAssets(context: Context) {
    assets = context.applicationContext.assets
}

actual fun readBundledText(name: String): String {
    val manager = checkNotNull(assets) { "initBundledAssets was not called" }
    return manager.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
}
