package app.squigmatch.android.device

import app.squigmatch.shared.device.ui.PhoneDevice
import app.squigmatch.shared.device.ui.PhoneDeviceUi
import app.squigmatch.shared.device.ui.PhoneWaiting
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.match.effectiveSource

/** The view model's state as the shared phone screen reads it. Nothing is decided here: only copied. */
fun DeviceUi.toPhoneUi(sources: List<WriteSource>, source: WriteSource?, waiting: PhoneWaiting?, nowIso: String): PhoneDeviceUi =
    PhoneDeviceUi(
        scanned = scanned, showAll = showAll, bluetooth = bluetooth,
        devices = visible.map {
            PhoneDevice(it.name, it.title, it.idText, it.permitted, it.info, it.isBluetooth, it.connected, it.btTarget?.needsAudio == true)
        },
        hiddenCount = devices.size,
        selected = device?.name,
        busy = busy, planning = planning, errorBanner = errorBanner, canRetryError = canRetryError, waiting = waiting,
        read = read, readAt = readAt, activeSlot = activeSlot, shownSlot = shownSlot, compare = compare, known = known,
        names = names, freqs = freqs, dac = dac, dacSpecs = dacSpecs,
        undoText = undoTop?.text,
        savedPresets = savedPresets, recentHistory = recentHistory, sources = sources, source = source, nowIso = nowIso,
    )

/** [chosen] if it is still there. With none chosen, a flat editor EQ does not come before a fit or the clipboard. */
fun sourceToOffer(chosen: WriteSource?, available: List<WriteSource>, editorIsFlat: Boolean): WriteSource? =
    effectiveSource(chosen, if (editorIsFlat) available.sortedBy { it == WriteSource.EditorEq } else available)
