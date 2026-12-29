package app.squigmatch.desktop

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

/** All the sizes, so Windows picks a sharp one for the taskbar and for Alt+Tab. */
fun java.awt.Window.setAppIcon() {
    iconImages = appIconImages()
}
