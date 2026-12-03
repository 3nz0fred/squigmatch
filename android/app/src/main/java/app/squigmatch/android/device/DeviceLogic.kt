package app.squigmatch.android.device

import java.util.Locale

// Pure Kotlin (no Android imports): the texts and small rules of the Device EQ screen, mirroring
// squigmatch/ui/device_tab.py and fit_dialog.py, so they can be unit tested on the JVM.

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** An ISO-8601 local time ("2026-12-03T14:02:11") as "14:02" when it is on [nowIso]'s day, else "03 Dec 14:02". */
fun stampText(iso: String, nowIso: String): String {
    if (iso.length < 16 || iso[10] != 'T') return ""
    val month = iso.substring(5, 7).toIntOrNull()?.takeIf { it in 1..12 } ?: return ""
    val time = iso.substring(11, 16)
    return if (nowIso.length >= 10 && iso.substring(0, 10) == nowIso.substring(0, 10)) time
    else "${iso.substring(8, 10)} ${MONTHS[month - 1]} $time"
}

/**
 * The line under the chart saying where the shown EQ comes from. [readAt] is "HH:mm" of the last read of the active
 * slot. [known] is the remembered entry (null if never seen).
 */
fun slotCaption(isActive: Boolean, readAt: String?, haveActiveEq: Boolean, known: KnownSlotDto?, nowIso: String): String =
    when {
        isActive && haveActiveEq -> "Active" + if (!readAt.isNullOrEmpty()) " · read $readAt" else ""
        known != null -> {
            val at = stampText(known.saved, nowIso)
            when (known.source) {
                "written" -> "Remembered from your write at $at"
                "restored" -> "Remembered from your restore at $at"
                else -> "Last read at $at"
            }
        }
        else -> "Not read yet — activate it to read it"
    }

private fun signedDb(v: Double): String = String.format(Locale.US, "%+.1f", v).replace('-', '−')

/** "10 bands · −3.0 dB": the band count and the pre-gain. */
fun bandsSummary(bands: Int, pregain: Double): String =
    "$bands band${if (bands == 1) "" else "s"} · ${signedDb(pregain)} dB"

/** "8.5 kHz" or "250 Hz". */
fun hzText(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%.1f kHz", hz / 1000).replace(".0 kHz", " kHz")
    else String.format(Locale.US, "%.0f Hz", hz)

fun planHeading(exact: Boolean, model: String): String = if (exact) "Ready to write" else "Fitted to the $model's limits"

fun planSummary(rmsDb: Double, maxDb: Double, maxAtHz: Double): String =
    if (maxDb < 0.05) "The device stores this EQ exactly as it is."
    else String.format(Locale.US, "Within %.1f dB on average, worst %.1f dB at %s", rmsDb, maxDb, hzText(maxAtHz))

/** "01", "02"… for the writable slots, in order; "" for a built-in preset. */
fun slotNumber(slots: List<app.squigmatch.android.DeviceSlotDto>, id: Int): String {
    val users = slots.filter { it.writable }
    val i = users.indexOfFirst { it.id == id }
    return if (i < 0) "" else String.format(Locale.US, "%02d", i + 1)
}

// ---------------------------------------------------------------------------------------------- undo

/** What undoing one device action does. Undoing never records another undo. */
sealed interface UndoAction {
    /** Re-select a slot (the "EQ off" slot of a device that has one included). */
    data class GoBackTo(val slot: Int) : UndoAction
    /** Flip the EQ switch back (devices where on/off doesn't change the slot). */
    data class SetEnabled(val on: Boolean) : UndoAction
    data class DacBack(val name: String, val oldValueJson: String) : UndoAction
    /** Restore the newest backup, then make [thenSlot] (the slot that was playing before the write) active again. */
    data class RestoreBackup(val thenSlot: Int?) : UndoAction
}

data class UndoEntry(val deviceKey: String, val text: String, val action: UndoAction)

/** The last [max] device actions, newest last. Immutable: every change returns a new stack. */
data class UndoStack(val entries: List<UndoEntry> = emptyList(), val max: Int = 20) {
    fun push(entry: UndoEntry): UndoStack = copy(entries = (entries + entry).takeLast(max))

    /** The newest entry of this device. */
    fun top(deviceKey: String): UndoEntry? = entries.lastOrNull { it.deviceKey == deviceKey }

    fun without(entry: UndoEntry): UndoStack {
        val i = entries.lastIndexOf(entry)
        return if (i < 0) this else copy(entries = entries.filterIndexed { j, _ -> j != i })
    }
}

/** "turn the EQ back off" / "switch back to USER1": the undo text for a change away from slot [prev]. */
fun backToText(prev: Int, disabledSlot: Int?, nameOf: (Int) -> String): String =
    if (prev == disabledSlot) "turn the EQ back off" else "switch back to ${nameOf(prev)}"

// ---------------------------------------------------------------------------------------------- device list

/** What decides whether the screen has to change when the USB list is scanned again. */
data class DeviceSig(val name: String, val permitted: Boolean, val raw: String, val audio: Boolean)

/** True when a scan found nothing new: a background scan must then leave the UI state alone (no blinking). */
fun sameDevices(a: List<DeviceSig>, b: List<DeviceSig>): Boolean = a == b

/** The devices to list: audio-looking ones, or all of them with "Show all USB devices" on. */
fun visibleDevices(all: List<DeviceSig>, showAll: Boolean): List<DeviceSig> = if (showAll) all else all.filter { it.audio }
