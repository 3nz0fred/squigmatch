package app.squigmatch.desktop.chrome

/** WM_NCHITTEST results the window answers with. */
object Hit {
    const val TRANSPARENT = -1
    const val CLIENT = 1
    const val CAPTION = 2
    const val MAXBUTTON = 9
    const val LEFT = 10
    const val RIGHT = 11
    const val TOP = 12
    const val TOPLEFT = 13
    const val TOPRIGHT = 14
    const val BOTTOM = 15
    const val BOTTOMLEFT = 16
    const val BOTTOMRIGHT = 17
}

/** A rectangle in window client pixels. */
data class PxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

/**
 * What a point in the window means to Windows: an edge or corner to resize from, the maximise button (so the Windows 11
 * snap layouts appear over it), the title bar's draggable part (caption), or ordinary content. [clients] are the title
 * bar's pressable parts (tabs, search, buttons): they stay content so Compose gets the pointer. A maximised window has no
 * resize edges. Pure: the window procedure only converts the cursor to client pixels.
 */
fun chromeHit(
    x: Int, y: Int, width: Int, height: Int,
    border: Int, titleHeight: Int, maximized: Boolean,
    maxButton: PxRect?, clients: List<PxRect>,
    resizable: Boolean = true,
    /** The top edge is thinner than the others (half the border: 4 px at 100%), so it does not eat the top of the title bar's buttons and tabs, as in Windows. */
    topBand: Int = (border / 2).coerceAtLeast(1),
): Int {
    if (x < 0 || y < 0 || x >= width || y >= height) return Hit.CLIENT
    if (!maximized && resizable) {
        val corner = border * 2
        val l = x < border
        val r = x >= width - border
        val t = y < topBand
        val b = y >= height - border
        if (t || b) {
            val left = x < corner
            val right = x >= width - corner
            return when {
                t && left -> Hit.TOPLEFT
                t && right -> Hit.TOPRIGHT
                t -> Hit.TOP
                left -> Hit.BOTTOMLEFT
                right -> Hit.BOTTOMRIGHT
                else -> Hit.BOTTOM
            }
        }
        if (l || r) {
            val top = y < corner
            val bottom = y >= height - corner
            return when {
                l && top -> Hit.TOPLEFT
                l && bottom -> Hit.BOTTOMLEFT
                l -> Hit.LEFT
                r && top -> Hit.TOPRIGHT
                r && bottom -> Hit.BOTTOMRIGHT
                else -> Hit.RIGHT
            }
        }
    }
    if (y >= titleHeight) return Hit.CLIENT
    if (maxButton != null && maxButton.contains(x, y)) return Hit.MAXBUTTON
    if (clients.any { it.contains(x, y) }) return Hit.CLIENT
    return Hit.CAPTION
}
