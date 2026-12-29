package app.squigmatch.desktop.chrome

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Earbuds
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StackedLineChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.desktop.appIconImage
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.components.smFocusRing
import app.squigmatch.shared.ui.components.smInteraction
import app.squigmatch.shared.ui.tokens.LocalSmFonts
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The tooltip of everything the title bar shows that is not built yet. */
const val LATER_PHASE = "Coming in a later phase"

/** One of the app's screens as a tab. Only [enabled] ones can be chosen. */
data class ChromeTab(val title: String, val icon: ImageVector, val enabled: Boolean)

val ChromeTabs = listOf(
    ChromeTab("IEMs", Icons.Rounded.Earbuds, true),
    ChromeTab("Headphones", Icons.Rounded.Headphones, true),
    ChromeTab("Compare", Icons.Rounded.StackedLineChart, true),
    ChromeTab("EQ editor", Icons.Rounded.Tune, true),
    ChromeTab("Device EQ", Icons.Rounded.Usb, true),
    ChromeTab("Presets", Icons.Rounded.LibraryMusic, true),
)

/** The narrowest the window can be made, in dp. */
const val MIN_WINDOW_WIDTH_DP = 1000
// The bar's widths. When it is too narrow for everything, the parts give way in this order: the status text, the search box
// (down to SearchMin), the device chip (ellipsis, down to ChipMin), and last the tabs that are not selected become icons.
private val BarSpacing = 10.dp
private val TabSpacing = 4.dp
private val SearchMax = 290.dp
private const val SEARCH_PLACEHOLDER = "Search IEMs, presets, actions"
private val SearchMin = 130.dp
/** The search box shows its "Ctrl K" hint from this width. */
private val ShortcutFrom = 180.dp
private val ChipMin = 110.dp
/** Always left free in the status area, so there is somewhere to drag the window by. */
private val DragMin = 32.dp
/** The status text is shown only when at least this much of it fits (or all of it); else only a problem shows, as a dot with a tooltip. */
private val StatusMin = 90.dp
/** The title bar's height: overlays start below it so the bar keeps dragging the window. */
val TitleBarHeight = 46.dp
private val BarHeight = TitleBarHeight

/**
 * What the title bar sits on when the window is transparent over the system backdrop (Mica): the window colour at
 * [SURFACE_ALPHA], so the bar's text keeps its contrast over any wallpaper, and the disabled labels at [DISABLED_ALPHA]
 * of their muted colour. The legibility test composites exactly these over worst-case wallpapers.
 */
object TitleBarInk {
    const val SURFACE_ALPHA = 0.85f
    const val DISABLED_ALPHA = 0.8f
}

/** Marks a title bar part as pressable: the native window hands it the pointer instead of dragging the window by it. */
@Composable
private fun Modifier.chromeClient(regions: ChromeRegions?, key: Any): Modifier {
    if (regions == null) return this
    DisposableEffect(regions, key) { onDispose { regions.client(key, null) } }
    return this.onGloballyPositioned { c -> c.boundsInWindow().let { regions.client(key, PxRect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())) } }
}

/**
 * The window's title bar (Reference design 2): the brand, the screen tabs, the engine status, the search box, the device
 * chip, settings and the window buttons. Its empty parts drag the window. With [chrome] the buttons act on the native
 * window, and the maximise button is the one Windows draws its snap layouts over; without it (a screenshot render) they
 * are inert.
 */
@Composable
fun TitleBar(
    status: String,
    statusOk: Boolean,
    chrome: NativeChrome?,
    modifier: Modifier = Modifier,
    selected: Int = 0,
    onSelect: (Int) -> Unit = {},
    deviceName: String? = null,
    /** Opens the Device EQ tab when the device chip is clicked. */
    onDevice: (() -> Unit)? = null,
    /** Opens the global quick-search / command dialog (Ctrl+K). */
    onSearch: (() -> Unit)? = null,
    /** Opens the Settings & Appearance dialog. */
    onSettings: (() -> Unit)? = null,
    /** The window is transparent over the system backdrop: the bar gets its own surface and a hairline under it. */
    windowBacked: Boolean = false,
    /** Where the pressable parts and the maximise button report their bounds (the native window's; a test passes its own). */
    regions: ChromeRegions? = chrome?.regions,
    /** A newer version that can be had, told quietly beside the device chip; null shows nothing. */
    update: String? = null,
    onUpdate: () -> Unit = {},
) {
    val t = LocalSmTokens.current
    val heightPx = with(LocalDensity.current) { BarHeight.roundToPx() }
    SideEffect { regions?.titleHeight = heightPx }
    val surface = if (windowBacked) Modifier.background(t.bg.copy(alpha = TitleBarInk.SURFACE_ALPHA)).drawBehind { drawRect(t.line, Offset(0f, size.height - 1f), Size(size.width, 1f)) } else Modifier
    // the window buttons are measured first and always get their full width; the rest is laid out in what remains
    // an inactive window mutes its title bar
    Row(modifier.fillMaxWidth().height(BarHeight).then(surface).alpha(if (chrome?.active == false) 0.7f else 1f)) {
        BarItems(
            Modifier.weight(1f).fillMaxHeight().clipToBounds().padding(start = 14.dp, end = BarSpacing),
            status, statusOk, regions, selected, onSelect, deviceName, onDevice, onSearch, onSettings, update, onUpdate,
        )
        WindowButtons(chrome, regions)
    }
}

/** Everything left of the window buttons, sized to the width it is given (see the widths above). */
@Composable
private fun BarItems(
    modifier: Modifier,
    status: String,
    statusOk: Boolean,
    regions: ChromeRegions?,
    selected: Int,
    onSelect: (Int) -> Unit,
    deviceName: String?,
    onDevice: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    onSettings: (() -> Unit)?,
    update: String?,
    onUpdate: () -> Unit,
) {
    SubcomposeLayout(modifier) { c ->
        val w = c.maxWidth
        val h = c.maxHeight
        val gap = BarSpacing.roundToPx()
        val searchMin = SearchMin.roundToPx()
        val chipMin = ChipMin.roundToPx()
        fun part(id: String, content: @Composable () -> Unit) = subcompose(id, content).single()
        fun upTo(width: Int) = Constraints(maxWidth = width, maxHeight = h)
        fun exactly(width: Int) = Constraints(minWidth = width, maxWidth = width, maxHeight = h)

        val brand = part("brand") { Brand() }.measure(upTo(w))
        val settings = part("settings") { SettingsButton(regions, onSettings) }.measure(upTo(w))
        val chipPart = part("device") { DeviceChip(deviceName, regions, onDevice) }
        val chipWanted = chipPart.maxIntrinsicWidth(h)
        // how wide the tabs are with all their labels: measured, never placed
        val labelled = part("probe") { Tabs(selected, false, null, {}, Modifier.clearAndSetSemantics {}) }.maxIntrinsicWidth(h)
        // brand, tabs, status, search, device, settings: five gaps
        val base = brand.width + settings.width + 5 * gap + DragMin.roundToPx()
        // the update notice gives up its words before the device name is cut or a tab gives up its label
        val updateWords = update != null && base + gap + labelled + searchMin + chipWanted +
            part("updateProbe") { UpdateNotice(update, false, null, {}, Modifier.clearAndSetSemantics {}) }.maxIntrinsicWidth(h) <= w
        val notice = update?.let { part("update") { UpdateNotice(it, !updateWords, regions, onUpdate) }.measure(upTo(w)) }
        val fixed = base + (notice?.let { it.width + gap } ?: 0)
        val compact = fixed + labelled + searchMin + minOf(chipWanted, chipMin) > w
        val tabs = part("tabs") { Tabs(selected, compact, regions, onSelect) }.measure(Constraints(maxHeight = h))

        val free = (w - fixed - tabs.width).coerceAtLeast(0)
        val chip = chipPart.measure(upTo(minOf(chipWanted, maxOf(chipMin, free - searchMin), free)))
        val searchWidth = minOf(SearchMax.roundToPx(), (free - chip.width).coerceAtLeast(0))
        val search = part("search") { SearchBox(searchWidth >= ShortcutFrom.roundToPx(), regions, onSearch) }.measure(exactly(searchWidth))
        val statusWidth = (w - brand.width - tabs.width - search.width - chip.width - settings.width - (notice?.let { it.width + gap } ?: 0) - 5 * gap).coerceAtLeast(0)
        // the engine's status takes the free space, which is also the drag area
        val wanted = part("statusProbe") { Status(status, statusOk, Modifier.clearAndSetSemantics {}) }.maxIntrinsicWidth(h)
        val readable = statusWidth >= minOf(wanted, StatusMin.roundToPx())
        val engine = part("status") {
            if (readable) Status(status, statusOk) else StatusAnchor(status, statusOk, regions)
        }.measure(exactly(statusWidth))

        layout(w, h) {
            var x = 0
            for (p in listOfNotNull(brand, tabs, engine, search, notice, chip, settings)) {
                p.placeRelative(x, (h - p.height) / 2)
                x += p.width + gap
            }
        }
    }
}

@Composable
private fun Tabs(selected: Int, compact: Boolean, regions: ChromeRegions?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(TabSpacing), verticalAlignment = Alignment.CenterVertically) {
        ChromeTabs.forEachIndexed { i, tab -> TabItem(tab, i == selected, compact && i != selected, regions) { onSelect(i) } }
    }
}

@Composable
private fun Status(status: String, statusOk: Boolean, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    // an error is told by a dot in the error colour; the words stay in the muted text colour, which keeps its contrast over any wallpaper
    Row(modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(7.dp, Alignment.End), Alignment.CenterVertically) {
        if (!statusOk) Box(Modifier.size(8.dp).background(t.bad, CircleShape))
        SmText(status, Modifier.weight(1f, fill = false), color = t.tx2, size = 12.sp, align = TextAlign.End)
    }
}

/** A problem with no room for its words: a red dot, with the full text in its tooltip. */
@Composable
private fun StatusAnchor(status: String, statusOk: Boolean, regions: ChromeRegions?) {
    // with no room for its words, an all-is-well status is left out (a dot on its own says nothing); a problem keeps its red dot
    if (status.isBlank() || statusOk) { Box(Modifier); return }
    val t = LocalSmTokens.current
    Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.chromeClient(regions, "status").width(16.dp).height(30.dp).semantics { contentDescription = status },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(8.dp).background(t.bad, CircleShape))
            SmTooltipLayer(status)
        }
    }
}

@Composable
private fun UpdateNotice(version: String, iconOnly: Boolean, regions: ChromeRegions?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val said = "SquigMatch $version is available"
    SmButton(
        if (iconOnly) null else "Update available",
        onClick,
        modifier.chromeClient(regions, "update"),
        icon = Icons.Rounded.NewReleases,
        tooltip = "$said. Opens the release page.",
        contentDescription = said,
    )
}

@Composable
private fun SettingsButton(regions: ChromeRegions?, onSettings: (() -> Unit)?) {
    SmButton(
        null,
        { onSettings?.invoke() },
        Modifier.chromeClient(regions, "settings"),
        icon = Icons.Rounded.Settings,
        enabled = onSettings != null,
        tooltip = if (onSettings != null) "Settings & Appearance" else LATER_PHASE,
        contentDescription = "Settings",
    )
}

@Composable
private fun Brand() {
    Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val px = with(LocalDensity.current) { 20.dp.roundToPx() }
        val icon = remember(px) { appIconImage(px).toComposeImageBitmap() }
        Image(icon, null, Modifier.size(20.dp), filterQuality = FilterQuality.High)
        SmText("SquigMatch", weight = FontWeight.SemiBold, size = 13.sp)
    }
}

@Composable
private fun TabItem(tab: ChromeTab, selected: Boolean, iconOnly: Boolean, regions: ChromeRegions?, onClick: () -> Unit) {
    val t = LocalSmTokens.current
    val source = remember { MutableInteractionSource() }
    val st = source.smInteraction(tab.enabled)
    val shape = RoundedCornerShape(8.dp)
    val fg = if (selected) t.tx else if (!tab.enabled) t.tx2.copy(alpha = TitleBarInk.DISABLED_ALPHA) else if (st.hovered) t.tx else t.tx2
    val fill = if (selected) t.s1 else if (st.hovered) t.s2 else Color.Transparent
    Box(
        Modifier.chromeClient(regions, tab.title)
            .smFocusRing(st.focused, 8.dp, t.acText)
            .height(34.dp)
            .clip(shape).background(fill, shape)
            .then(if (selected) Modifier.drawBehind {
                val inset = 12.dp.toPx()
                drawRoundRect(t.acText, Offset(inset, size.height - 6.dp.toPx()), Size(size.width - 2 * inset, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
            } else Modifier)
            .hoverable(source, tab.enabled)
            .clickable(source, null, enabled = tab.enabled, role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected; if (iconOnly) contentDescription = tab.title },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.padding(horizontal = if (iconOnly) 9.dp else 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(tab.icon, null, Modifier.size(18.dp), tint = fg)
            if (!iconOnly) SmText(tab.title, color = fg, weight = if (selected) FontWeight.SemiBold else FontWeight.Normal, size = 13.sp)
        }
        SmTooltipLayer(if (!tab.enabled) LATER_PHASE else null)
    }
}

@Composable
private fun SearchBox(shortcut: Boolean, regions: ChromeRegions?, onClick: (() -> Unit)?) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(8.dp)
    val enabled = onClick != null
    val src = remember { MutableInteractionSource() }
    val st = src.smInteraction(enabled)
    val fill = if (st.hovered) t.s3 else t.s2
    BoxWithConstraints(
        Modifier.chromeClient(regions, "search").height(32.dp)
            .alpha(if (enabled) 1f else 0.6f)
            .smFocusRing(st.focused, 8.dp, t.acText)
            .clip(shape).background(fill, shape).border(1.dp, t.line2, shape)
            .hoverable(src, enabled)
            .then(if (onClick != null) Modifier.clickable(src, null, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp)
            .semantics { contentDescription = "Global search" },
        contentAlignment = Alignment.CenterStart,
    ) {
        // the placeholder is shown whole or shortened to its first word, never cut
        val measurer = rememberTextMeasurer()
        val style = TextStyle(fontSize = 12.5.sp, fontFamily = LocalSmFonts.current.pick(false, FontWeight.Normal), letterSpacing = 0.sp)
        val hintStyle = style.copy(fontSize = 11.sp)
        val px = LocalDensity.current
        // icon 18 and the gap after it; "Ctrl K" (its chip, padding and gap) gives way before the words do (the tooltip keeps it)
        val room = constraints.maxWidth - with(px) { (18.dp + 8.dp).roundToPx() }
        val hint = measurer.measure("Ctrl K", hintStyle).size.width + with(px) { (12.dp + 8.dp).roundToPx() }
        val wordsWidth = measurer.measure(SEARCH_PLACEHOLDER, style, softWrap = false).size.width
        val placeholder = if (wordsWidth <= room) SEARCH_PLACEHOLDER else "Search"
        val showHint = shortcut && (wordsWidth + hint <= room || placeholder != SEARCH_PLACEHOLDER)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = t.tx2)
            SmText(placeholder, Modifier.weight(1f), color = t.tx2, size = 12.5.sp)
            if (showHint) Box(Modifier.background(t.s3, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) { SmText("Ctrl K", color = t.tx2, size = 11.sp) }
        }
        SmTooltipLayer(if (enabled) "Quick search & actions (Ctrl+K)" else LATER_PHASE)
    }
}

/** Who the app is talking to: the device's name when one is connected, "No device" otherwise. */
@Composable
private fun DeviceChip(name: String?, regions: ChromeRegions?, onClick: (() -> Unit)?) {
    val t = LocalSmTokens.current
    val on = name != null
    val shape = RoundedCornerShape(16.dp)
    val label = if (on) "$name connected" else "No device"
    // a long name is cut with an ellipsis: the tooltip and the spoken name keep all of it
    Box(
        Modifier.chromeClient(regions, "device").height(32.dp)
            .clip(shape)
            .background(if (on) t.acs else t.s2, shape)
            .then(if (on) Modifier else Modifier.border(1.dp, t.line2, shape))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).drawBehind { if (on) drawCircle(t.okGlow, radius = size.width / 2 + 3.dp.toPx()) }.background(if (on) t.ok else t.tx2, CircleShape))
            SmText(label, color = if (on) t.onAcs else t.tx2, weight = FontWeight.SemiBold, size = 12.5.sp)
        }
        SmTooltipLayer(if (on) label else null)
    }
}

private enum class Glyph { Minimize, Maximize, Restore, Close }

@Composable
private fun WindowButtons(chrome: NativeChrome?, regions: ChromeRegions?) {
    Row(Modifier.fillMaxHeight()) {
        CaptionButton(Glyph.Minimize, "Minimize", chrome != null, Modifier.chromeClient(regions, "min"), hover = null, pressed = false) { chrome?.minimize() }
        if (regions != null) DisposableEffect(regions) { onDispose { regions.maxButton = null } }
        CaptionButton(
            if (chrome?.maximized == true) Glyph.Restore else Glyph.Maximize, if (chrome?.maximized == true) "Restore" else "Maximize", chrome != null,
            Modifier.onGloballyPositioned { c -> regions?.maxButton = c.boundsInWindow().let { PxRect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) } },
            hover = chrome?.maxHover, pressed = chrome?.maxPressed == true,
        ) { chrome?.toggleMaximize() }
        CaptionButton(Glyph.Close, "Close", chrome != null, Modifier.chromeClient(regions, "close"), hover = null, pressed = false) { chrome?.close() }
    }
}

/** A window button: 46 dp wide, the full bar high, a drawn glyph. [hover] null means it tracks the pointer itself; otherwise the native window reports it. */
@Composable
private fun CaptionButton(glyph: Glyph, label: String, live: Boolean, modifier: Modifier, hover: Boolean?, pressed: Boolean, onClick: () -> Unit) {
    val t = LocalSmTokens.current
    val source = remember { MutableInteractionSource() }
    val st = source.smInteraction(live)
    val over = hover ?: st.hovered
    val down = pressed || (hover == null && st.pressed)
    val danger = glyph == Glyph.Close
    val fill = when {
        !over -> Color.Transparent
        danger -> if (down) Color(0xFF9E2218) else Color(0xFFC42B1C)
        else -> if (down) t.s4 else t.s3
    }
    val fg = if (danger && over) Color.White else if (over) t.tx else t.tx2
    Box(
        modifier.width(46.dp).fillMaxHeight().background(fill)
            .smFocusRing(st.focused, 0.dp, t.acText, gap = (-3).dp)
            .then(
                if (hover == null) Modifier.hoverable(source, live).clickable(source, null, enabled = live, role = Role.Button, onClick = onClick)
                // the maximise button: the native window handles the pointer, the keyboard comes here (Enter or Space)
                else Modifier.focusable(live, source).onKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.Spacebar)) { onClick(); true } else false
                },
            )
            .semantics { contentDescription = label; role = Role.Button; if (hover != null) onClick { onClick(); true } }
            .drawBehind {
                val s = 10.dp.toPx()
                val x = (size.width - s) / 2
                val y = (size.height - s) / 2
                val w = 1.dp.toPx().coerceAtLeast(1f)
                val line = Stroke(w, cap = StrokeCap.Butt)
                when (glyph) {
                    Glyph.Minimize -> drawLine(fg, Offset(x, y + s / 2), Offset(x + s, y + s / 2), w)
                    Glyph.Maximize -> drawRect(fg, Offset(x + w / 2, y + w / 2), Size(s - w, s - w), style = line)
                    Glyph.Restore -> {
                        val k = s * 0.8f
                        drawRect(fg, Offset(x + w / 2, y + s - k + w / 2), Size(k - w, k - w), style = line)
                        drawLine(fg, Offset(x + s - k + w / 2, y + w / 2), Offset(x + s - w / 2, y + w / 2), w)
                        drawLine(fg, Offset(x + s - w / 2, y), Offset(x + s - w / 2, y + k), w)
                    }
                    Glyph.Close -> { drawLine(fg, Offset(x, y), Offset(x + s, y + s), w); drawLine(fg, Offset(x + s, y), Offset(x, y + s), w) }
                }
            },
    )
}
