package app.squigmatch.desktop

import com.sun.jna.Native
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** The icon's sizes, smallest first, read from `squigmatch.ico` (made by packaging/make_desktop_icon.py; its entries are PNGs). */
private val icons: List<BufferedImage> by lazy {
    val bytes = object {}.javaClass.getResourceAsStream("/squigmatch.ico")!!.use { it.readBytes() }
    val ico = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    List(ico.getShort(4).toInt()) { i ->
        val entry = 6 + 16 * i
        ImageIO.read(ByteArrayInputStream(bytes, ico.getInt(entry + 12), ico.getInt(entry + 8)))
    }.sortedBy { it.width }
}

fun appIconImages(): List<BufferedImage> = icons

/** The smallest size at least [px] wide, or the largest there is. */
fun appIconImage(px: Int): BufferedImage = icons.firstOrNull { it.width >= px } ?: icons.last()

internal const val PREVIEW_APP_ID = "SquigMatch.Desktop.Preview"

private interface Shell32 : StdCallLibrary {
    fun SetCurrentProcessExplicitAppUserModelID(id: WString): Int
}

/** Match the installed shortcuts before creating any windows. A shell failure must not block startup. */
internal fun setPreviewIdentity() {
    if (!System.getProperty("os.name").startsWith("Windows")) return
    val result = runCatching {
        Native.load("shell32", Shell32::class.java).SetCurrentProcessExplicitAppUserModelID(WString(PREVIEW_APP_ID))
    }
    if (result.getOrNull() != 0) System.err.println("[desktop] Could not set the Windows taskbar identity")
}

/** All the sizes, so Windows picks a sharp one for the taskbar and for Alt+Tab. */
fun java.awt.Window.setAppIcon() {
    iconImages = appIconImages()
}
