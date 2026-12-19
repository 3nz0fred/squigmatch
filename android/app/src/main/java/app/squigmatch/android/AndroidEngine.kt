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
    @Volatile private var lazyInstance: Engine? = null
    @Volatile private var bridgeInstance: ChaquopyBridge? = null
    /** Its own lock: handing out the lazy engine (on the main thread) must never wait for Python.start, which holds [this]. */
    private val lazyLock = Any()

    /** Starts Python once (blocks the first time) and points the engine's data folder at the app's private files. */
    private fun bridgeOf(context: Context): ChaquopyBridge = bridgeInstance ?: synchronized(this) {
        bridgeInstance ?: run {
            if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
            val bridge = Python.getInstance().getModule("squigmatch_mobile.bridge")
            // The earlier (Toga) app kept its caches and lists in files/data/squigmatch: use the same
            // folder, so updating keeps My IEMs and Favourites.
            bridge.callAttr("start", context.filesDir.resolve("data/squigmatch").absolutePath)
            ChaquopyBridge(bridge).also { bridgeInstance = it }
        }
    }

    /** Start Python once and point the engine's data folder at the app's private files. */
    fun get(context: Context): Engine = instance ?: synchronized(this) {
        instance ?: Engine(bridgeOf(context)).also { instance = it }
    }

    /**
     * An engine to hand out at once: Python is started by its first call, which every caller makes off the main thread (the
     * Match view models do all their engine calls on an IO dispatcher). A failed start is reported by that call, in words.
     */
    fun lazy(context: Context): Engine = lazyInstance ?: synchronized(lazyLock) {
        lazyInstance ?: Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String {
                val bridge = try { bridgeOf(context) } catch (e: Exception) { throw Engine.EngineError("The engine couldn't start. Restart the app.") }
                return bridge.call(fn, args)
            }
        }).also { lazyInstance = it }
    }
}
