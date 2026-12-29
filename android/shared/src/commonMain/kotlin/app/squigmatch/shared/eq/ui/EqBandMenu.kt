package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.eq.EQ_BAND_TYPES
import app.squigmatch.shared.eq.EQ_MAX_BANDS
import app.squigmatch.shared.eq.SharedEqEditorUi
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.eqShapeName
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.roundToInt

/** A band's menu: which band, and where to open (in pixels from the page's corner). */
internal data class BandMenuAt(val band: Int, val at: Offset)

/**
 * Right-click: [onMenu] gets the spot in this element and in the window. It takes the click before what is inside
 * sees it, so nothing is dragged or selected by the right button.
 */
internal fun Modifier.bandMenu(onMenu: (local: Offset, window: Offset) -> Unit): Modifier = composed {
    val open by rememberUpdatedState(onMenu)
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    onGloballyPositioned { place = it }.pointerInput(Unit) {
        awaitPointerEventScope {
            var held = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val secondary = event.buttons.isSecondaryPressed
                if (!held && !secondary) continue
                if (!held && event.type == PointerEventType.Press) {
                    val spot = event.changes.first().position
                    place?.takeIf { it.isAttached }?.let { open(spot, it.localToRoot(spot)) }
                }
                held = secondary
                event.changes.forEach { it.consume() }
            }
        }
    }
}

/** Type, on or off, duplicate and delete. Each is one undo step. */
@Composable
internal fun EqBandMenu(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi, menu: BandMenuAt, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val i = menu.band
    val band = ui.eq.band(i) ?: return
    fun act(action: () -> Unit) { onDismiss(); action() }
    Box(Modifier.offset { IntOffset(menu.at.x.roundToInt(), menu.at.y.roundToInt()) }.size(1.dp)) {
        DropdownMenu(true, onDismiss, containerColor = t.s3, border = BorderStroke(1.dp, t.line2)) {
            SmText("Band ${i + 1}", Modifier.offset(x = 12.dp), color = t.tx2, size = 12.sp)
            EQ_BAND_TYPES.forEach { type ->
                DropdownMenuItem(
                    text = { SmText(eqShapeName(type)) },
                    onClick = { act { vm.edit(i) { it.copy(type = type) } } },
                    trailingIcon = if (band.type == type) ({ Icon(Icons.Rounded.Check, "Chosen", Modifier.size(16.dp), tint = t.acText) }) else null,
                )
            }
            DropdownMenuItem(text = { SmText(if (band.enabled) "Turn off" else "Turn on") }, onClick = { act { vm.toggleBypass(i) } })
            DropdownMenuItem(text = { SmText("Duplicate") }, enabled = ui.eq.bands.size < EQ_MAX_BANDS, onClick = { act { vm.duplicate(i) } })
            DropdownMenuItem(text = { SmText("Delete") }, onClick = { act { vm.remove(i) } })
        }
    }
}
