package app.squigmatch.shared.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineProblem
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

// Pure shared logic for Device EQ screens across Windows & Android.

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** An ISO-8601 local time ("2026-12-03T14:02:11") as "14:02" when it is on [nowIso]'s day, else "03 Dec 14:02". */
fun stampText(iso: String, nowIso: String): String {
    if (iso.length < 16 || iso[10] != 'T') return ""
    val month = iso.substring(5, 7).toIntOrNull()?.takeIf { it in 1..12 } ?: return ""
    val time = iso.substring(11, 16)
    return if (nowIso.length >= 10 && iso.substring(0, 10) == nowIso.substring(0, 10)) time
    else "${iso.substring(8, 10)} ${MONTHS[month - 1]} $time"
}

/** Where the shown EQ comes from. */
fun slotCaption(isActive: Boolean, readAt: String?, haveActiveEq: Boolean, known: KnownSlotDto?, nowIso: String): String =
    when {
        isActive && haveActiveEq -> "Active" + if (!readAt.isNullOrEmpty()) " \u00b7 read $readAt" else ""
        known != null -> {
            val at = stampText(known.saved, nowIso)
            when (known.source) {
                "written" -> "Remembered from your write at $at"
                "restored" -> "Remembered from your restore at $at"
                else -> "Last read at $at"
            }
        }
        else -> "Not read yet \u2014 select it to read it"
    }

fun signedDb(v: Double): String = String.format(Locale.US, "%+.1f", v).replace('-', '\u2212')

fun bandsSummary(bands: Int, pregain: Double): String =
    "$bands band${if (bands == 1) "" else "s"} \u00b7 ${signedDb(pregain)} dB"

fun hzText(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%.1f kHz", hz / 1000).replace(".0 kHz", " kHz")
    else String.format(Locale.US, "%.0f Hz", hz)

fun planHeading(exact: Boolean, model: String): String = if (exact) "Ready to write" else "Fitted to the $model's limits"

fun planSummary(rmsDb: Double, maxDb: Double, maxAtHz: Double): String =
    if (maxDb < 0.05) "The device stores this EQ exactly as it is."
    else String.format(Locale.US, "Within %.1f dB on average, worst %.1f dB at %s", rmsDb, maxDb, hzText(maxAtHz))

fun slotNumber(slots: List<DeviceSlotDto>, id: Int): String {
    val users = slots.filter { it.writable }
    val i = users.indexOfFirst { it.id == id }
    return if (i < 0) "" else String.format(Locale.US, "%02d", i + 1)
}

fun defaultTargetSlot(info: DeviceInfoDto, active: Int?): Int? =
    info.slots.firstOrNull { it.id == active && it.writable }?.id ?: info.slots.firstOrNull { it.writable }?.id

fun targetSlot(info: DeviceInfoDto, shown: Int?, active: Int?): Int? =
    info.slots.firstOrNull { it.id == shown && it.writable }?.id ?: defaultTargetSlot(info, active)

fun flatEqDocument(): EqDocument = EqDocument(0.0, listOf(EqBandDto("PK", 1000.0, 0.0, 1.0, true)))

/** Supported, writable device offered to Match Fit settings (returns null if none). */
fun connectedOffer(device: SharedDeviceEntry?): SharedDeviceEntry? =
    device?.takeIf { it.permitted && it.info.supported && it.info.slots.any { s -> s.writable } && it.connected != false }

// ---------------------------------------------------------------------------------------------- undo

sealed interface UndoAction {
    data class GoBackTo(val slot: Int) : UndoAction
    data class SetEnabled(val on: Boolean) : UndoAction
    data class DacBack(val name: String, val oldValueJson: String) : UndoAction
    /** Writes [backupPath] (the file that write saved) back, then makes [thenSlot] active. */
    data class RestoreBackup(val thenSlot: Int?, val backupPath: String) : UndoAction
}

data class UndoEntry(val deviceKey: String, val text: String, val action: UndoAction)

data class UndoStack(val entries: List<UndoEntry> = emptyList(), val max: Int = 20) {
    fun push(entry: UndoEntry): UndoStack = copy(entries = (entries + entry).takeLast(max))
    fun top(deviceKey: String): UndoEntry? = entries.lastOrNull { it.deviceKey == deviceKey }
    fun without(entry: UndoEntry): UndoStack {
        val i = entries.lastIndexOf(entry)
        return if (i < 0) this else copy(entries = entries.filterIndexed { j, _ -> j != i })
    }
}

fun backToText(prev: Int, disabledSlot: Int?, nameOf: (Int) -> String): String =
    if (prev == disabledSlot) "turn the EQ back off" else "switch back to ${nameOf(prev)}"

/** Whether Undo can go back to [prev]: some earbuds play presets of their own that SquigMatch can't select again. */
fun canGoBackTo(prev: Int, disabledSlot: Int?, slots: List<DeviceSlotDto>): Boolean = prev == disabledSlot || slots.any { it.id == prev }

fun undoLabel(text: String): String = "Undo: $text"

// ---------------------------------------------------------------------------------------------- device list

data class DeviceSig(val name: String, val permitted: Boolean, val raw: String, val audio: Boolean, val connected: Boolean? = null)

data class SelCandidate(val name: String, val usable: Boolean, val offlineBluetooth: Boolean)

fun moveOffOfflineBluetooth(keep: String?, list: List<SelCandidate>, userPicked: Boolean = false): String? {
    if (userPicked) return keep
    val current = list.firstOrNull { it.name == keep } ?: return keep
    if (!current.offlineBluetooth) return keep
    return list.firstOrNull { it.usable && !it.offlineBluetooth }?.name ?: keep
}

fun userPickStands(userPicked: Boolean, before: Set<String>, after: Set<String>): Boolean = userPicked && before == after

fun sameDevices(a: List<DeviceSig>, b: List<DeviceSig>): Boolean = a == b

fun devicePickerLabel(title: String, supported: Boolean): String = if (supported) title else "$title (not supported)"

// ---------------------------------------------------------------------------------------------- slot names

const val SLOT_NAME_MAX = 40

fun cleanSlotName(text: String): String = text.trim().split(Regex("\\s+")).joinToString(" ").take(SLOT_NAME_MAX).trim()

fun slotLabel(slot: DeviceSlotDto, names: Map<Int, String>): String =
    names[slot.id]?.takeIf { it.isNotBlank() } ?: slot.name

fun slotLabelOf(info: DeviceInfoDto, names: Map<Int, String>, id: Int): String {
    val slot = info.slots.firstOrNull { it.id == id }
    return when {
        slot != null -> slotLabel(slot, names)
        id == info.disabledSlot -> "EQ off"
        else -> "slot $id"
    }
}

// ---------------------------------------------------------------------------------------------- DAC settings

data class DacChoice(val valueJson: String, val label: String)

data class DacRow(val name: String, val label: String, val choices: List<DacChoice>, val selected: Int)

fun sameDacValue(a: JsonElement, b: JsonElement): Boolean {
    val x = a as? JsonPrimitive ?: return a == b
    val y = b as? JsonPrimitive ?: return false
    val xn = x.content.toDoubleOrNull()
    return x.content == y.content || (xn != null && xn == y.content.toDoubleOrNull())
}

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

/** Whether the device reports the DAC setting it was asked for (some ignore one without saying). */
fun dacTook(updated: JsonObject, name: String, valueJson: String): Boolean =
    updated[name]?.let { sameDacValue(Engine.json.parseToJsonElement(valueJson), it) } == true

// ---------------------------------------------------------------------------------------------- stopped part way

/** The slot a write or restore left part way, or null when it didn't. */
fun partSlotOf(problem: EngineProblem?): Int? =
    problem?.takeIf { it.code == "write_incomplete" || it.code == "restore_incomplete" }?.int("slot")

/**
 * The backup of what a restore that stopped part way replaced, when it is worth an Undo entry; else "". [alreadyPart]:
 * the slot was half written before (a retry), so what it "replaced" is only the half.
 */
fun replacedWorthUndoing(problem: EngineProblem?, alreadyPart: Boolean): String =
    if (alreadyPart || problem?.code != "restore_incomplete") "" else problem.text("backup")

/** The slot that plays after a restore; null (not known) when the earlier one couldn't be selected again. */
fun activeAfterRestore(res: HwRestoreDto): Int? = res.active ?: res.slot.takeIf { res.warnings.isEmpty() }

// ---------------------------------------------------------------------------------------------- tiles & legend

data class StatTiles(val pregain: String, val bands: String, val peak: String, val active: String)

fun statTiles(shown: Pair<Int, Double>?, peakDb: Double?, activeSlot: Int?, activeName: String?): StatTiles = StatTiles(
    pregain = shown?.let { "${signedDb(it.second)} dB" } ?: "\u2013",
    bands = shown?.first?.toString() ?: "\u2013",
    peak = peakDb?.let { "${signedDb(it)} dB" } ?: "\u2013",
    active = activeName ?: activeSlot?.toString() ?: "\u2013",
)

enum class LegendKind { SHOWN, ACTIVE, COMPARED }

data class LegendEntry(val slot: Int, val label: String, val kind: LegendKind)

fun legendEntries(
    shown: Int?, active: Int?, compare: Set<Int>, nameOf: (Int) -> String, hasCurve: (Int) -> Boolean,
): List<LegendEntry> = buildList {
    if (shown != null) add(LegendEntry(shown, nameOf(shown), LegendKind.SHOWN))
    if (active != null && active != shown && hasCurve(active)) add(LegendEntry(active, "${nameOf(active)} (active)", LegendKind.ACTIVE))
    compare.sorted().filter { it != shown && it != active && hasCurve(it) }
        .forEach { add(LegendEntry(it, nameOf(it), LegendKind.COMPARED)) }
}

fun dumpShareSubject(vid: Int, pid: Int): String = "SquigMatch device dump %04X:%04X".format(vid, pid)

fun filterTypeLabel(type: String): String = when (type) {
    "PK" -> "Peak"
    "LSC" -> "Low shelf"
    "HSC" -> "High shelf"
    "BP" -> "Band-pass"
    "LPQ" -> "Low-pass"
    "HPQ" -> "High-pass"
    "AP" -> "All-pass"
    else -> type
}

// ---------------------------------------------------------------------------------------------- what to load

/** The row the user selected, if it is still there and usable; never another one in its place. */
fun chosenSource(items: List<QuickLoadSource>, selectedId: String?): QuickLoadSource? =
    items.firstOrNull { it.id == selectedId && it.enabled }

/**
 * The row taken when the user has picked none: the first usable one. An EQ editor that does nothing (all 0 dB) is passed
 * over, and nothing is taken past a row that is still loading. Either can still be picked by hand.
 */
fun firstChoice(items: List<QuickLoadSource>): String? {
    for (item in items) {
        if (item.pending) return null
        val flat = item.id == "editor" && item.eq?.let { eq -> eq.bands.none { it.enabled && it.gain != 0.0 } } == true
        if (item.enabled && !flat) return item.id
    }
    return null
}

/** The id of the row handed over from Match, the editor or Presets. */
const val HANDED_SOURCE_ID = "handed"
