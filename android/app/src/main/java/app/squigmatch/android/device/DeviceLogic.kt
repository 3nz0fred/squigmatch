package app.squigmatch.android.device

import app.squigmatch.shared.device.DacSpecDto
import app.squigmatch.shared.device.KnownSlotDto

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
fun slotNumber(slots: List<app.squigmatch.shared.DeviceSlotDto>, id: Int): String {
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
    /** Writes [backupPath] (the file that write saved) back, then makes [thenSlot] (the slot playing before it) active. */
    data class RestoreBackup(val thenSlot: Int?, val backupPath: String) : UndoAction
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

/** The undo entry of a write that saved [backup]; null when there is no backup to put back. */
fun undoForWrite(deviceKey: String, slotName: String, prevActive: Int?, backup: String): UndoEntry? =
    if (backup.isBlank()) null
    else UndoEntry(deviceKey, "put back what $slotName held before the write", UndoAction.RestoreBackup(prevActive, backup))

/** The undo entry of a restore that saved what it [replaced]; null when there is nothing to put back. */
fun undoForRestore(deviceKey: String, prevActive: Int?, replaced: String): UndoEntry? =
    if (replaced.isBlank()) null else UndoEntry(deviceKey, "undo the restore", UndoAction.RestoreBackup(prevActive, replaced))

/** "turn the EQ back off" / "switch back to USER1": the undo text for a change away from slot [prev]. */
fun backToText(prev: Int, disabledSlot: Int?, nameOf: (Int) -> String): String =
    if (prev == disabledSlot) "turn the EQ back off" else "switch back to ${nameOf(prev)}"

// ---------------------------------------------------------------------------------------------- device list

/** What decides whether the screen has to change when the USB list is scanned again. */
data class DeviceSig(val name: String, val permitted: Boolean, val raw: String, val audio: Boolean, val connected: Boolean? = null)

/** One entry of the Device list as far as choosing the selected one goes. */
data class SelCandidate(val name: String, val usable: Boolean, val offlineBluetooth: Boolean)

/**
 * The selected device after a scan: a Bluetooth device that is paired but switched off gives way to a usable device
 * that is here (so Fit offers it). Anything else keeps its selection.
 */
fun moveOffOfflineBluetooth(keep: String?, list: List<SelCandidate>, userPicked: Boolean = false): String? {
    if (userPicked) return keep                       // the user chose it (to look at its cached slots, say): leave it
    val current = list.firstOrNull { it.name == keep } ?: return keep
    if (!current.offlineBluetooth) return keep
    return list.firstOrNull { it.usable && !it.offlineBluetooth }?.name ?: keep
}

/** Whether the user's own pick still stands after a scan: it ends when devices appeared or disappeared. */
fun userPickStands(userPicked: Boolean, before: Set<String>, after: Set<String>): Boolean = userPicked && before == after

/** True when a scan found nothing new: a background scan must then leave the UI state alone (no blinking). */
fun sameDevices(a: List<DeviceSig>, b: List<DeviceSig>): Boolean = a == b

/** The devices to list: audio-looking ones, or all of them with "Show all USB devices" on. */
fun visibleDevices(all: List<DeviceSig>, showAll: Boolean): List<DeviceSig> = if (showAll) all else all.filter { it.audio }

/** The device list entry: an unsupported device says so (as the desktop's list does). */
fun devicePickerLabel(title: String, supported: Boolean): String = if (supported) title else "$title (not supported)"

/** Show the empty-state "Show all USB devices" button: nothing is listed and the list isn't already unfiltered. */
fun showAllShortcut(scanned: Boolean, showAll: Boolean, listed: Int): Boolean = scanned && !showAll && listed == 0

/**
 * The slots left once [missing] ones are hidden. [current] may be a newer bank than the scan's [raw] ids (known only
 * once read): hidden ones come back from [raw] only while [current] is still a part of it.
 */
fun slotsWithout(current: List<DeviceSlotDto>, raw: List<DeviceSlotDto>, missing: Collection<Int>): List<DeviceSlotDto> {
    val scanned = raw.map { it.id }.toSet()
    return (if (current.all { it.id in scanned }) raw else current).filter { it.id !in missing }
}

// ---------------------------------------------------------------------------------------------- slot names

/** The longest slot name kept (the engine cuts at the same length: hwpeq.service.SLOT_NAME_MAX). */
const val SLOT_NAME_MAX = 40

/** A typed slot name as it is stored: whitespace collapsed, trimmed, at most [SLOT_NAME_MAX] characters. */
fun cleanSlotName(text: String): String = text.trim().split(Regex("\\s+")).joinToString(" ").take(SLOT_NAME_MAX).trim()

/** What a slot is called on screen: the user's own name if there is one, else the device's. */
fun slotLabel(slot: DeviceSlotDto, names: Map<Int, String>): String =
    names[slot.id]?.takeIf { it.isNotBlank() } ?: slot.name

/** [slotLabel] for a slot id: "EQ off" for the disabled slot, "slot N" for one the device doesn't list. */
fun slotLabelOf(info: DeviceInfoDto, names: Map<Int, String>, id: Int): String {
    val slot = info.slots.firstOrNull { it.id == id }
    return when {
        slot != null -> slotLabel(slot, names)
        id == info.disabledSlot -> "EQ off"
        else -> "slot $id"
    }
}

// ---------------------------------------------------------------------------------------------- DAC settings

/** One choice of a DAC setting: [valueJson] goes to `hw_set_dac`. */
data class DacChoice(val valueJson: String, val label: String)

/** One row of the DAC card: a friendly [label], the [choices] and which one is [selected]. */
data class DacRow(val name: String, val label: String, val choices: List<DacChoice>, val selected: Int)

private fun sameDacValue(a: JsonElement, b: JsonElement): Boolean {
    val x = a as? JsonPrimitive ?: return a == b
    val y = b as? JsonPrimitive ?: return false
    val xn = x.content.toDoubleOrNull()
    return x.content == y.content || (xn != null && xn == y.content.toDoubleOrNull())
}

/**
 * The DAC settings as the desktop shows them: a setting it knows gets its label and its choices; any other is shown
 * under its own name with its current value as the only choice. A current value that isn't among the choices is added.
 */
fun dacRows(dac: JsonObject, specs: Map<String, DacSpecDto>): List<DacRow> =
    dac.map { (name, value) ->
        val spec = specs[name]
        val choices = spec?.options.orEmpty().map { DacChoice(it.value.toString(), it.label) }.toMutableList()
        var at = spec?.options.orEmpty().indexOfFirst { sameDacValue(it.value, value) }
        if (at < 0) {
            choices += DacChoice(value.toString(), (value as? JsonPrimitive)?.content ?: value.toString())
            at = choices.size - 1
        }
        DacRow(name, spec?.label ?: name, choices, at)
    }

// ---------------------------------------------------------------------------------------------- texts, tiles, legend

/** The Undo button: it says what it undoes ("Undo: switch back to USER1"). */
fun undoLabel(text: String): String = "Undo: $text"

/** The three stat tiles under the chart: pre-gain and band count of the shown slot, and the playing slot. */
data class StatTiles(val pregain: String, val bands: String, val active: String)

/** [shown] is the shown slot's (band count, pre-gain), null when it hasn't been read. */
fun statTiles(shown: Pair<Int, Double>?, activeSlot: Int?, activeName: String?): StatTiles = StatTiles(
    pregain = shown?.let { "${signedDb(it.second)} dB" } ?: "–",
    bands = shown?.first?.toString() ?: "–",
    active = activeName ?: activeSlot?.toString() ?: "–",
)

/** The note to give before an EQ opens in the editor when bands can't come along (low-pass, high-pass...), else null. */
fun editorDropNote(warnings: List<String>): String? =
    warnings.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString(" ")

enum class LegendKind { SHOWN, ACTIVE, COMPARED }

/** One entry of the chart legend; only a compared slot can be removed (its x). */
data class LegendEntry(val slot: Int, val label: String, val kind: LegendKind)

/**
 * The legend as the desktop draws it, in display order: the shown slot, the active one (dashed, only while another
 * is shown and its curve is known), then the compared slots that have a curve. A compared slot that is the shown or
 * the active one is already drawn as that.
 */
fun legendEntries(
    shown: Int?, active: Int?, compare: Set<Int>, nameOf: (Int) -> String, hasCurve: (Int) -> Boolean,
): List<LegendEntry> = buildList {
    if (shown != null) add(LegendEntry(shown, nameOf(shown), LegendKind.SHOWN))
    if (active != null && active != shown && hasCurve(active)) add(LegendEntry(active, "${nameOf(active)} (active)", LegendKind.ACTIVE))
    compare.sorted().filter { it != shown && it != active && hasCurve(it) }
        .forEach { add(LegendEntry(it, nameOf(it), LegendKind.COMPARED)) }
}

/** The subject line of a shared support dump. */
fun dumpShareSubject(vid: Int, pid: Int): String = "SquigMatch device dump %04X:%04X".format(vid, pid)
