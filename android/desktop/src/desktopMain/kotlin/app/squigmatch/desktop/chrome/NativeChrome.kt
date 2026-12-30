package app.squigmatch.desktop.chrome

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Window
import java.util.concurrent.ConcurrentHashMap

/** The title bar's pressable parts and the maximise button, in client pixels, as the layout reports them. Read by the window procedure thread. */
class ChromeRegions {
    private val clients = ConcurrentHashMap<Any, PxRect>()
    @Volatile var maxButton: PxRect? = null
    @Volatile var titleHeight: Int = 0
    fun client(key: Any, rect: PxRect?) { if (rect == null) clients.remove(key) else clients[key] = rect }
    fun clients(): List<PxRect> = clients.values.toList()
}

private interface User32 : Library {
    fun SetWindowLongPtrW(hwnd: Pointer, index: Int, value: Callback): Pointer?
    fun SetWindowLongPtrW(hwnd: Pointer, index: Int, value: Long): Pointer?
    fun GetWindowLongPtrW(hwnd: Pointer, index: Int): Pointer
    fun CallWindowProcW(previous: Pointer, hwnd: Pointer, msg: Int, wParam: Long, lParam: Long): Long
    fun DefWindowProcW(hwnd: Pointer, msg: Int, wParam: Long, lParam: Long): Long
    fun SetWindowPos(hwnd: Pointer, after: Pointer?, x: Int, y: Int, cx: Int, cy: Int, flags: Int): Boolean
    fun GetClientRect(hwnd: Pointer, rect: Pointer): Boolean
    fun ScreenToClient(hwnd: Pointer, point: Pointer): Boolean
    fun IsZoomed(hwnd: Pointer): Boolean
    fun ShowWindow(hwnd: Pointer, command: Int): Boolean
    fun PostMessageW(hwnd: Pointer, msg: Int, wParam: Long, lParam: Long): Boolean
    fun GetDpiForWindow(hwnd: Pointer): Int
    fun GetSystemMetricsForDpi(index: Int, dpi: Int): Int
    fun TrackMouseEvent(track: Pointer): Boolean
    fun MonitorFromWindow(hwnd: Pointer, flags: Int): Pointer?
    fun GetMonitorInfoW(monitor: Pointer, info: Pointer): Boolean
    fun EnumChildWindows(parent: Pointer, callback: EnumProc, lParam: Long): Boolean
}

private interface DwmApi : Library {
    fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
    fun DwmExtendFrameIntoClientArea(hwnd: Pointer, margins: Pointer): Int
}

private interface WndProc : StdCallLibrary.StdCallCallback { fun callback(hwnd: Pointer, msg: Int, wParam: Long, lParam: Long): Long }
private interface EnumProc : StdCallLibrary.StdCallCallback { fun callback(hwnd: Pointer, lParam: Long): Boolean }

private const val GWLP_WNDPROC = -4
private const val GWL_STYLE = -16
private const val WS_CAPTION = 0xC00000
private const val WS_THICKFRAME = 0x40000
private const val WS_SYSMENU = 0x80000
private const val WS_MINIMIZEBOX = 0x20000
private const val WS_MAXIMIZEBOX = 0x10000
private const val WM_SIZE = 0x5
private const val WM_GETMINMAXINFO = 0x24
private const val WM_NCCALCSIZE = 0x83
private const val WM_NCHITTEST = 0x84
private const val WM_NCACTIVATE = 0x86
private const val WM_MOUSEMOVE = 0x200
private const val WM_NCMOUSEMOVE = 0xA0
private const val WM_NCLBUTTONDOWN = 0xA1
private const val WM_NCLBUTTONUP = 0xA2
private const val WM_NCLBUTTONDBLCLK = 0xA3
private const val WM_NCMOUSELEAVE = 0x2A2
private const val WM_NCDESTROY = 0x82
private const val WM_SYSCOMMAND = 0x112
// WM_DISPLAYCHANGE and WM_POWERBROADCAST (PBT_APMRESUMESUSPEND / PBT_APMRESUMEAUTOMATIC).
internal fun isResumeMessage(msg: Int, param: Long) =
    msg == 0x007e || (msg == 0x0218 && (param == 7L || param == 18L))

private const val WM_DPICHANGED = 0x2E0
private const val SC_CLOSE = 0xF060
private const val SM_CXSIZEFRAME = 32
private const val SM_CXPADDEDBORDER = 92
private const val SW_MAXIMIZE = 3
private const val SW_MINIMIZE = 6
private const val SW_RESTORE = 9
private const val SWP_FRAMECHANGED_ONLY = 0x37   // NOMOVE | NOSIZE | NOZORDER | NOACTIVATE | FRAMECHANGED
private const val TME_LEAVE_NONCLIENT = 0x12     // TME_LEAVE | TME_NONCLIENT
private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
private const val DWMWA_SYSTEMBACKDROP_TYPE = 38

/** The size of TRACKMOUSEEVENT: cbSize, dwFlags, a handle, dwHoverTime, padded to the pointer size (24 on x64, 16 on x86). */
internal fun trackMouseEventSize(pointerSize: Int): Int = (8 + pointerSize + 4 + pointerSize - 1) / pointerSize * pointerSize

/** Whether the window now has a native handle other than the one the chrome was installed on (0 or null: no peer at the moment). */
internal fun handleChanged(installed: Long?, current: Long?): Boolean = current != null && current != 0L && current != installed

/**
 * Notices that a window got a new native handle (its peer was destroyed and made again: removeNotify then addNotify, or a
 * display change that recreated it) and then calls [onChange] once with the new handle. [currentHandle] reads the handle the
 * window has now; null while it has no peer.
 */
internal class HandleWatcher(private val currentHandle: () -> Long?, private val onChange: (Long) -> Unit) {
    private var installed: Long? = null

    /** Records the handle the chrome is installed on. */
    fun installedOn(handle: Long?) { installed = handle }

    /** Compares with the window's handle now; reinstalls through [onChange] when it differs. Returns whether it did. */
    fun check(): Boolean {
        val now = currentHandle()
        if (!handleChanged(installed, now)) return false
        installed = now
        onChange(now!!)
        return true
    }
}

/**
 * Native Windows behaviour for an undecorated AWT/Compose window with a Compose title bar. The window gets its resize
 * frame and minimise/maximise styles back (not the caption: with the frame extended for Mica, DWM would draw its own
 * caption buttons over the title bar) and a window procedure that
 *  - makes the whole window client area (so no native title bar shows) while DWM keeps the shadow and rounded corners,
 *  - limits a maximised window to the monitor's work area (without a caption Windows would cover the taskbar),
 *  - answers WM_NCHITTEST from [chromeHit]: drag area, resize edges and corners, and HTMAXBUTTON over the maximise button,
 *    which is what makes the Windows 11 snap layouts appear on hover. Windows then does the dragging, double-click
 *    maximise, Win+Arrow snapping and edge resizing itself.
 * The renderer's own child window (Skiko) is subclassed too: it answers "transparent" wherever the parent should decide.
 * Windows only; [install] returns false elsewhere or on failure and the window keeps working without the native parts.
 */
class NativeChrome(private val window: Window, val regions: ChromeRegions, private val onResume: () -> Unit = {}) {
    var maximized by mutableStateOf(false); private set
    var maxHover by mutableStateOf(false); private set
    var maxPressed by mutableStateOf(false); private set
    var active by mutableStateOf(true); private set

    private val user32 = runCatching { Native.load("user32", User32::class.java) }.getOrNull()
    private val dwm = runCatching { Native.load("dwmapi", DwmApi::class.java) }.getOrNull()
    private var top: Pointer? = null
    private val previous = ConcurrentHashMap<Long, Pointer>()
    private val proc = object : WndProc { override fun callback(hwnd: Pointer, msg: Int, wParam: Long, lParam: Long): Long = handle(hwnd, msg, wParam, lParam) }
    private val enumProc = object : EnumProc { override fun callback(hwnd: Pointer, lParam: Long): Boolean { subclass(hwnd); return true } }
    private val scratch = Memory(48)

    private var sheetOfGlass = false
    private var darkTitle: Boolean? = null
    private var backdropType: Int? = null
    private var listening = false
    private val watcher = HandleWatcher(
        { runCatching { Native.getComponentPointer(window)?.let { Pointer.nativeValue(it) } }.getOrNull() },
        { reinstall() },
    )
    private val hierarchyListener = java.awt.event.HierarchyListener { e ->
        // the peer was made or destroyed: after a new one the chrome has to go onto the new window handle
        if (e.changeFlags and java.awt.event.HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) {
            if (window.isDisplayable) javax.swing.SwingUtilities.invokeLater { watcher.check() }
            else top = null   // the old procedure entries stay until their window is destroyed (WM_NCDESTROY)
        }
    }

    private val hwnd: Pointer? get() = top

    /** Attaches to the window's native handle. Call once the window is showing (its peer exists). */
    fun install(sheetOfGlass: Boolean = false): Boolean {
        val u = user32 ?: return false
        if (!System.getProperty("os.name").startsWith("Windows")) return false
        this.sheetOfGlass = sheetOfGlass
        if (!listening) { listening = true; window.addHierarchyListener(hierarchyListener) }
        return try {
            val h = Native.getComponentPointer(window) ?: return false
            top = h
            watcher.installedOn(Pointer.nativeValue(h))
            val style = u.GetWindowLongPtrW(h, GWL_STYLE)
            u.SetWindowLongPtrW(h, GWL_STYLE, Pointer.nativeValue(style).let { it and WS_CAPTION.toLong().inv() } or (WS_THICKFRAME or WS_SYSMENU or WS_MINIMIZEBOX or WS_MAXIMIZEBOX).toLong())
            subclass(h)
            rescan()
            maximized = u.IsZoomed(h)
            dwm?.let {
                it.DwmSetWindowAttribute(h, DWMWA_WINDOW_CORNER_PREFERENCE, IntByReference(2), 4)
                // one pixel of the frame in the client area: that is what keeps the window's shadow without a native frame
                val e = if (sheetOfGlass) -1 else 0
                val m = Memory(16).also { m -> m.setInt(0, e); m.setInt(4, e); m.setInt(8, if (sheetOfGlass) -1 else 1); m.setInt(12, e) }
                it.DwmExtendFrameIntoClientArea(h, m)
            }
            u.SetWindowPos(h, null, 0, 0, 0, 0, SWP_FRAMECHANGED_ONLY)
            true
        } catch (e: Throwable) {
            System.err.println("[desktop] native window chrome unavailable: $e")
            false
        }
    }

    /** Subclasses any child windows created since (the renderer's surface appears with the first frame). */
    fun rescan() { val h = top ?: return; user32?.EnumChildWindows(h, enumProc, 0) }

    /** The window got a new native handle: put the subclass, the frame styles, the dark title and the backdrop on it again. */
    private fun reinstall() {
        System.err.println("[desktop] window handle changed: installing the native chrome again")
        if (install(sheetOfGlass)) {
            darkTitle?.let { setDarkTitle(it) }
            backdropType?.let { setBackdrop(it) }
            rescan()
        }
    }

    /** After a DPI change (a move to a monitor with another scale): the frame and the renderer's surface may need the chrome again. */
    private fun afterDpiChange() {
        watcher.check()   // a recreated window handle is reinstalled by this
        val h = top ?: return
        user32?.SetWindowPos(h, null, 0, 0, 0, 0, SWP_FRAMECHANGED_ONLY)
        rescan()
    }

    fun setDarkTitle(dark: Boolean) { darkTitle = dark; hwnd?.let { dwm?.DwmSetWindowAttribute(it, DWMWA_USE_IMMERSIVE_DARK_MODE, IntByReference(if (dark) 1 else 0), 4) } }

    /** Mica behind the window ([type] 2), or off ([type] 1). Only visible where the content is transparent. */
    fun setBackdrop(type: Int): Int { backdropType = type; return setBackdropNow(type) }

    private fun setBackdropNow(type: Int): Int = hwnd?.let { dwm?.DwmSetWindowAttribute(it, DWMWA_SYSTEMBACKDROP_TYPE, IntByReference(type), 4) } ?: -1

    fun minimize() { hwnd?.let { user32?.ShowWindow(it, SW_MINIMIZE) } }
    fun toggleMaximize() { hwnd?.let { user32?.ShowWindow(it, if (user32.IsZoomed(it)) SW_RESTORE else SW_MAXIMIZE) } }
    fun close() { hwnd?.let { user32?.PostMessageW(it, WM_SYSCOMMAND, SC_CLOSE.toLong(), 0) } }

    private fun subclass(h: Pointer) {
        val u = user32 ?: return
        val key = Pointer.nativeValue(h)
        if (previous.containsKey(key)) return
        // the old procedure is known before ours is in place: a message that arrives in between is still forwarded
        previous[key] = u.GetWindowLongPtrW(h, GWLP_WNDPROC)
        if (u.SetWindowLongPtrW(h, GWLP_WNDPROC, proc) == null) previous.remove(key)
    }

    private fun handle(h: Pointer, msg: Int, wParam: Long, lParam: Long): Long {
        val u = user32!!
        val old = previous[Pointer.nativeValue(h)] ?: return u.DefWindowProcW(h, msg, wParam, lParam)
        try {
            val isTop = h == top
            if (isTop && isResumeMessage(msg, wParam)) onResume()
            when (msg) {
                WM_NCHITTEST -> {
                    val hit = hitAt(lParam)
                    if (hit != Hit.CLIENT) return if (isTop) hit.toLong() else Hit.TRANSPARENT.toLong()
                }
                // the whole window is client area: no native title bar or frame is left to draw
                WM_NCCALCSIZE -> if (isTop && wParam != 0L) return 0
                // without a caption Windows would maximise over the taskbar: ask for the monitor's work area
                WM_GETMINMAXINFO -> if (isTop) {
                    val result = u.CallWindowProcW(old, h, msg, wParam, lParam)
                    val monitor = u.MonitorFromWindow(h, 2)   // MONITOR_DEFAULTTONEAREST
                    if (monitor != null) {
                        scratch.setInt(0, 40)
                        if (u.GetMonitorInfoW(monitor, scratch)) {
                            val info = Pointer(lParam)
                            val monitorLeft = scratch.getInt(4); val monitorTop = scratch.getInt(8)
                            val workLeft = scratch.getInt(20); val workTop = scratch.getInt(24); val workRight = scratch.getInt(28); val workBottom = scratch.getInt(32)
                            info.setInt(8, workRight - workLeft); info.setInt(12, workBottom - workTop)
                            info.setInt(16, workLeft - monitorLeft); info.setInt(20, workTop - monitorTop)
                        }
                    }
                    return result
                }
                WM_SIZE -> if (isTop) when (wParam.toInt()) { 2 -> maximized = true; 0 -> maximized = false }
                WM_NCMOUSEMOVE -> if (isTop) {
                    val over = wParam.toInt() == Hit.MAXBUTTON
                    if (over && !maxHover) { scratch.setInt(0, trackMouseEventSize(Native.POINTER_SIZE)); scratch.setInt(4, TME_LEAVE_NONCLIENT); scratch.setPointer(8, h); scratch.setInt((8 + Native.POINTER_SIZE).toLong(), 0); u.TrackMouseEvent(scratch) }
                    maxHover = over
                    if (!over) maxPressed = false
                }
                WM_NCMOUSELEAVE -> if (isTop) { maxHover = false; maxPressed = false }
                WM_NCLBUTTONDOWN -> if (isTop && wParam.toInt() == Hit.MAXBUTTON) { maxPressed = true; return 0 }
                WM_NCLBUTTONUP -> if (isTop && wParam.toInt() == Hit.MAXBUTTON) { maxPressed = false; toggleMaximize(); return 0 }
                WM_NCLBUTTONDBLCLK -> if (isTop && wParam.toInt() == Hit.MAXBUTTON) return 0
                // the pointer is over the window's content: the maximise button cannot still be hovered or held
                WM_MOUSEMOVE -> { maxHover = false; maxPressed = false }
                WM_NCACTIVATE -> if (isTop) active = wParam != 0L
                WM_NCDESTROY -> {
                    // forward first, then forget: the old procedure has to see the message that destroys the window
                    val result = u.CallWindowProcW(old, h, msg, wParam, lParam)
                    previous.remove(Pointer.nativeValue(h))
                    return result
                }
                WM_DPICHANGED -> if (isTop) javax.swing.SwingUtilities.invokeLater { afterDpiChange() }
            }
        } catch (e: Throwable) {
            System.err.println("[desktop] window procedure: $e")
        }
        return u.CallWindowProcW(old, h, msg, wParam, lParam)
    }

    private fun hitAt(lParam: Long): Int {
        val u = user32!!
        val h = top ?: return Hit.CLIENT
        val sx = lParam.toShort().toInt()
        val sy = (lParam shr 16).toShort().toInt()
        synchronized(scratch) {
            scratch.setInt(0, sx); scratch.setInt(4, sy)
            u.ScreenToClient(h, scratch)
            val x = scratch.getInt(0); val y = scratch.getInt(4)
            u.GetClientRect(h, scratch.share(16))
            val w = scratch.getInt(24); val hgt = scratch.getInt(28)
            val dpi = u.GetDpiForWindow(h)
            val border = u.GetSystemMetricsForDpi(SM_CXSIZEFRAME, dpi) + u.GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi)
            return chromeHit(x, y, w, hgt, border, regions.titleHeight, maximized, regions.maxButton, regions.clients(), (window as? java.awt.Frame)?.isResizable ?: true)
        }
    }
}

private interface NtDll : Library { fun RtlGetVersion(info: Pointer): Int }

/** Windows 11 22H2 (build 22621) is the first with the system backdrop attribute that Mica needs. */
private const val MICA_BUILD = 22621

/** The Windows build number, or 0 elsewhere or when it cannot be read. */
fun windowsBuild(): Int {
    if (!System.getProperty("os.name").startsWith("Windows")) return 0
    return try {
        val info = Memory(276).also { it.setInt(0, 276) }
        if (Native.load("ntdll", NtDll::class.java).RtlGetVersion(info) == 0) info.getInt(12) else 0
    } catch (e: Throwable) { 0 }
}

/**
 * Whether the window should be transparent with Mica behind it: Windows 11 22H2 or later, unless `-Dsquigmatch.mica=false`.
 * Decided before the window is made (a window cannot become transparent later).
 */
fun micaSupported(): Boolean = System.getProperty("squigmatch.mica") != "false" && windowsBuild() >= MICA_BUILD
