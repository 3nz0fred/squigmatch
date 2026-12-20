package app.squigmatch.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** One tab of [SmBottomBar]. [key] identifies it to the caller; [label] is the visible and spoken name. */
class SmNavItem(val key: String, val label: String, val icon: ImageVector)

/**
 * The bottom navigation bar of the phone layout (Reference design 2, phone.html): five tabs, each a 56 x 30 dp pill with
 * an icon over a 11.5 sp semibold label. The chosen tab's pill is the signal's tonal fill, its label the main text colour;
 * the others are muted. Flat: the panel colour; Glass: the blurred backdrop under the palette's glass tint.
 * A one-pixel line sits along the top. The gesture-navigation inset is part of the bar (the fill runs under it). Each tab's
 * hit area is the full width of its fifth of the bar, 64 dp high.
 */
@Composable
fun SmBottomBar(items: List<SmNavItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    // Glass: the one glass pane look (blur, then the palette's tint at its glass alpha, which keeps the labels legible); Flat: the panel colour
    val fill = if (t.glass) Modifier.smGlass() else Modifier.background(t.s1)
    Column(
        modifier.fillMaxWidth().then(fill)
            .drawBehind { drawLine(t.line, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 1f) }
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 4.dp, vertical = 4.dp).selectableGroup(),
            Arrangement.SpaceAround, Alignment.CenterVertically,
        ) {
            items.forEach { item -> NavTab(item, item.key == selected) { onSelect(item.key) } }
        }
    }
}

@Composable
private fun RowScope.NavTab(item: SmNavItem, selected: Boolean, onClick: () -> Unit) {
    val t = LocalSmTokens.current
    val source = remember { MutableInteractionSource() }
    val st = source.smInteraction()
    val pill = RoundedCornerShape(15.dp)
    val fg = if (selected) t.onAcs else if (st.hovered) t.tx else t.tx2
    val fill = when {
        selected -> if (st.pressed) t.acsPressed else if (st.hovered) t.acsHover else t.acs
        st.pressed -> t.s4
        st.hovered -> t.s3
        else -> androidx.compose.ui.graphics.Color.Transparent
    }
    Column(
        Modifier.weight(1f).heightIn(min = 64.dp)
            .selectable(selected, source, null, true, Role.Tab, onClick),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.width(56.dp).height(30.dp).smFocusRing(st.focused, 15.dp, t.acText).background(fill, pill),
            contentAlignment = Alignment.Center,
        ) { Icon(item.icon, null, Modifier.size(22.dp), tint = fg) }
        Box(Modifier.height(4.dp))
        SmText(item.label, color = if (selected) t.tx else t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
    }
}
