package app.squigmatch.android

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform

/** What a bridge call's result becomes: Python None arrives as Java null and reads "null" (as the desktop's SidecarBridge gives). */
internal fun pythonText(result: Any?): String = result?.toString() ?: "null"

/** The engine bridge on Android: the Python module `squigmatch_mobile.bridge`, run in-process by Chaquopy. */
class ChaquopyBridge(private val bridge: PyObject) : EngineBridge {
    override fun call(fn: String, args: List<Any?>): String = try {
        pythonText(bridge.callAttr(fn, *args.toTypedArray()))
    } catch (e: PyException) {
        // "ValueError: message" -> "message": the engine's messages are written for people
        throw Engine.EngineError(e.message?.substringAfter(": ", e.message ?: "")?.trim().orEmpty().ifEmpty { "Something went wrong." })
    }
}

object AndroidEngine {
    @Volatile private var instance: Engine? = null

    /** Start Python once and point the engine's data folder at the app's private files. */
    fun get(context: Context): Engine = instance ?: synchronized(this) {
        instance ?: run {
            if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
            val bridge = Python.getInstance().getModule("squigmatch_mobile.bridge")
            // The earlier (Toga) app kept its caches and lists in files/data/squigmatch: use the same
            // folder, so updating keeps My IEMs and Favourites.
            bridge.callAttr("start", context.filesDir.resolve("data/squigmatch").absolutePath)
            Engine(ChaquopyBridge(bridge)).also { instance = it }
        }
    }
}
