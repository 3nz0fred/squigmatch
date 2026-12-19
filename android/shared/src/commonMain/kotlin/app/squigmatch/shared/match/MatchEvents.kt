package app.squigmatch.shared.match

import app.squigmatch.shared.CurveRef

/**
 * Whether a restarted engine is taken back to where it was. Desktop runs a Python worker process that can die or hang and
 * be restarted ([Replay]: the view model keeps what was done to each side and the last settings, and plays them again).
 * Android runs Python in-process (Chaquopy), which has no restart, so it passes [None]: nothing is recorded and no replay
 * code runs.
 */
enum class ReplayPolicy { None, Replay }

/** What Compare can add for a side of Match: an index entry with its variant, or the target curve. */
sealed interface CompareRequest {
    data class Entry(val kind: String, val id: Int, val variant: Int) : CompareRequest
    data class Target(val kind: String, val ref: CurveRef) : CompareRequest
}

/**
 * One-shot hand-offs from Match to the rest of the app. The platform's navigation collects [MatchViewModel.events] and
 * does each one once (open the tab, call the Android or desktop device code...). Nothing here is state.
 */
sealed interface MatchEvent {
    /** "Compare" on a side: add [request] to the Compare tab ([title]: what to call it) and open it. */
    data class OpenCompare(val request: CompareRequest, val title: String) : MatchEvent

    /** "Edit in editor": load this kind's fitted EQ in the editor and open it. */
    data class EditFit(val kind: String) : MatchEvent

    /** "Save as preset": save this kind's fitted EQ under [name] ([presetKind] is the preset library's kind). */
    data class SavePreset(val kind: String, val name: String, val presetKind: String) : MatchEvent

    /** "Send to device" / "Send to DAC": the platform writes the fit to a device. [toConnected]: the connected device is the selected one. */
    data class SendToDevice(val kind: String, val toConnected: Boolean) : MatchEvent
}

/** A measurement file the user picked for a side that already holds something: asks whether to replace or add. */
data class PendingImport(val side: Side, val name: String, val text: String)

/**
 * What the selected Fit device means for the controls: the connected device (listed first, "(connected)"), the settings it
 * fixes (shown greyed out with its value) and the most bands it takes.
 */
data class DeviceLock(
    val selected: String,
    val connectedName: String?,
    val connectedSelected: Boolean,
    val options: List<String>,
    val shelvesLocked: Boolean,
    val locked: Map<String, String>,
    val bandCap: Int,
    val maxOut: Boolean,
) {
    /** The device that fixes the limit [field] (none while Max out is on: Max out has its own limits), or null. */
    fun limitLockedBy(field: LimitField): String? = locked[field.key]?.takeIf { !maxOut }

    /** Whether any limit is fixed by the device right now. */
    val anyLimitLocked: Boolean get() = LimitField.entries.any { limitLockedBy(it) != null }

    /** Whether the device fixes anything at all (the Fit card says "limits set by the device"). */
    val limitedByDevice: Boolean get() = locked.isNotEmpty()

    /** The label under the shelves switch while the device keeps it off. */
    val shelvesHint: String? get() = if (shelvesLocked) "${lockedHint(locked["shelves"] ?: selected)}: it doesn't have both low and high shelves." else null

    /** The Fit button's device line for a connected device ("Up to 10 bands · limits set by the device"). */
    val connectedDetail: String? get() = connectedName?.let { "Up to $bandCap bands" + if (limitedByDevice) " \u00b7 limits set by the device" else "" }

    /** Shown name of one device in the list. */
    fun labelOf(name: String): String = deviceLabel(name, connectedName)

    fun bandChipEnabled(n: Int): Boolean = bandChipEnabled(n, bandCap)
}
