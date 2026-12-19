package app.squigmatch.desktop

import androidx.compose.ui.awt.ComposeWindow
import kotlinx.coroutines.delay
import org.jetbrains.skia.DirectContext
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container

/** Skia keeps GPU geometry and textures it might draw again, up to this much (its own default is 256 MB). */
const val GPU_CACHE_MB = 64L

/**
 * Caps Skia's GPU resource cache for the window. The chart redraws about 60 times a second while a fit's live preview animates,
 * each frame with new paths, and Skia keeps the geometry of every one until the cache is full: on Direct3D 12 the process grew
 * by about 400 MB in two fits and stayed there. Skiko makes the context itself and offers no setting, so it is reached through
 * the renderer's private fields; if that fails (a Skiko update), the cache keeps Skia's default and the reason is logged.
 * Waits for the first frame, which is what creates the context.
 */
suspend fun capGpuCache(window: ComposeWindow, megabytes: Long = System.getProperty("squigmatch.gpuCacheMb")?.toLongOrNull() ?: GPU_CACHE_MB) {
    repeat(50) {
        val context = try { directContext(window) } catch (e: Exception) { System.err.println("[desktop] could not cap the GPU cache: $e"); return }
        if (context != null) {
            context.resourceCacheLimit = megabytes * 1024 * 1024
            return
        }
        delay(100)
    }
    System.err.println("[desktop] could not cap the GPU cache: no GPU context after 5 s (software renderer?)")
}

private fun findLayer(c: Component): SkiaLayer? =
    if (c is SkiaLayer) c else (c as? Container)?.components?.firstNotNullOfOrNull { findLayer(it) }

private fun privateField(owner: Class<*>, name: String): java.lang.reflect.Field = owner.getDeclaredField(name).also { it.isAccessible = true }

/** The renderer's Skia context, or null while there is none yet (before the first frame, or the software renderer). */
private fun directContext(window: ComposeWindow): DirectContext? {
    val layer = findLayer(window) ?: return null
    val redrawer = layer.javaClass.getMethod("getRedrawer\$skiko").invoke(layer) ?: return null
    val handler = try { privateField(redrawer.javaClass, "contextHandler").get(redrawer) } catch (_: NoSuchFieldException) { return null }
    return privateField(Class.forName("org.jetbrains.skiko.context.ContextHandler"), "context").get(handler) as DirectContext?
}
