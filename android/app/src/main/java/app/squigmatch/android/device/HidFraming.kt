package app.squigmatch.android.device

/** One USB interface, reduced to what choosing and framing needs (so it can be tested without Android). */
data class IfaceInfo(
    val id: Int,
    val usbClass: Int,
    val hasInterruptIn: Boolean,
    val hasInterruptOut: Boolean,
    val alternateSetting: Int = 0,
)

/** Direction/kind of a report parsed from a USB HID report descriptor. */
enum class ReportKind { INPUT, OUTPUT, FEATURE }

/** Summary of one report `(id, kind)` from a HID report descriptor. [bytes] excludes any leading report ID byte. */
data class HidReportInfo(
    val id: Int,
    val kind: ReportKind,
    val usagePage: Int,
    val bytes: Int,
)

/**
 * Pure HID report framing, descriptor parsing, and interface choice for [UsbHidTransport].
 *
 * On the wire, numbered reports (`reportId != 0`) carry `[reportId] + payload`, whereas unnumbered reports
 * (`reportId == 0`) carry only `payload`. Because Python's `_KotlinTransport` (bridge.py) always splits off a leading
 * report ID byte (`raw[0], raw[1:]`), [UsbHidTransport] prepends `0` to unnumbered input reports before returning them
 * from `read()`.
 */
object HidFraming {
    const val CLASS_HID = 3
    const val DESCRIPTOR_MAX = 4096

    // controlTransfer SET_REPORT: host-to-device | class | interface; request 0x09; value = type << 8 | id.
    const val SET_REPORT_REQUEST_TYPE = 0x21
    const val SET_REPORT_REQUEST = 0x09
    private const val REPORT_TYPE_OUTPUT = 0x02

    fun setReportValue(reportId: Int): Int = (REPORT_TYPE_OUTPUT shl 8) or (reportId and 0xFF)

    /**
     * Frames an outgoing report for the USB wire, zero-padded to at least [size] bytes without truncating [payload].
     * Numbered reports (`reportId != 0`) prefix `[reportId]`; unnumbered Report ID 0 sends `payload` directly with
     * no ID byte prefix.
     */
    fun frame(reportId: Int, payload: ByteArray, size: Int): ByteArray {
        if (reportId == 0) {
            val out = ByteArray(maxOf(size, payload.size))
            payload.copyInto(out, 0)
            return out
        }
        val out = ByteArray(maxOf(size, payload.size + 1))
        out[0] = reportId.toByte()
        payload.copyInto(out, 1)
        return out
    }

    /**
     * The first [count] bytes the device sent, or null when nothing arrived (a timeout or error).
     * When [numberedReports] is false (descriptor declares unnumbered Report ID 0), a leading `0` byte is prepended
     * so `_KotlinTransport` receives `[0] + payload`.
     */
    @JvmOverloads
    fun received(buffer: ByteArray, count: Int, numberedReports: Boolean = true): ByteArray? {
        if (count <= 0) return null
        val raw = buffer.copyOf(minOf(count, buffer.size))
        if (raw.isEmpty()) return null
        return if (numberedReports) raw else byteArrayOf(0) + raw
    }

    /**
     * Parses a USB HID report descriptor into `(id, kind)` report summaries in order of first appearance.
     * Short items only; long items (`0xFE`) are skipped. Truncated or malformed trailing bytes stop cleanly without
     * throwing, returning whatever reports were parsed before the error.
     */
    fun parseReportDescriptor(desc: ByteArray): List<HidReportInfo> {
        val reports = LinkedHashMap<Pair<Int, ReportKind>, ReportAccum>()
        val n = minOf(desc.size, DESCRIPTOR_MAX)
        var i = 0
        var page = 0
        var rid = 0
        var size = 0
        var count = 0
        val stack = ArrayDeque<IntArray>()

        while (i < n) {
            val prefix = desc[i].toInt() and 0xFF
            if (prefix == 0xFE) {
                val dataSize = if (i + 1 < n) (desc[i + 1].toInt() and 0xFF) else 0
                i += 3 + dataSize
                continue
            }
            val nbytes = when (prefix and 3) {
                0 -> 0
                1 -> 1
                2 -> 2
                else -> 4
            }
            if (i + 1 + nbytes > n) break
            var value = 0
            for (b in 0 until nbytes) {
                value = value or ((desc[i + 1 + b].toInt() and 0xFF) shl (8 * b))
            }
            val typ = (prefix ushr 2) and 3
            val tag = prefix ushr 4
            i += 1 + nbytes

            if (typ == 1) {
                when (tag) {
                    0 -> page = value
                    7 -> size = value
                    8 -> rid = value
                    9 -> count = value
                    0xA -> stack.addLast(intArrayOf(page, rid, size, count))
                    0xB -> if (stack.isNotEmpty()) {
                        val saved = stack.removeLast()
                        page = saved[0]
                        rid = saved[1]
                        size = saved[2]
                        count = saved[3]
                    }
                }
            } else if (typ == 0) {
                val kind = when (tag) {
                    0x8 -> ReportKind.INPUT
                    0x9 -> ReportKind.OUTPUT
                    0xB -> ReportKind.FEATURE
                    else -> null
                } ?: continue
                val key = rid to kind
                val acc = reports.getOrPut(key) { ReportAccum(rid, kind, page, 0L) }
                val bits = size.toLong() * count.toLong()
                if (bits > 0L) acc.bits += bits
            }
        }
        return reports.values.map {
            HidReportInfo(it.id, it.kind, it.usagePage, ((it.bits + 7L) / 8L).toInt())
        }
    }

    /**
     * True when incoming wire reports start with a report ID byte. An empty descriptor falls back to `true` so
     * devices whose descriptor could not be read keep legacy framing.
     */
    fun hasNumberedInputReports(reports: List<HidReportInfo>): Boolean {
        if (reports.isEmpty()) return true
        val inputs = reports.filter { it.kind == ReportKind.INPUT }
        return if (inputs.isNotEmpty()) inputs.any { it.id > 0 } else reports.any { it.id > 0 }
    }

    /**
     * Wire length (including the report ID byte when `reportId != 0`) for an outgoing report from [reports], or
     * [fallbackSize] when no matching output report is present.
     */
    fun outputWireSize(reports: List<HidReportInfo>, reportId: Int, fallbackSize: Int): Int {
        val match = reports.firstOrNull { it.kind == ReportKind.OUTPUT && it.id == reportId }
            ?: return fallbackSize
        return match.bytes + (if (reportId != 0) 1 else 0)
    }

    /** Input transfer buffer size: at least the largest descriptor input report, [endpointMaxPacketSize], and [minRead]. */
    fun inputBufferSize(reports: List<HidReportInfo>, endpointMaxPacketSize: Int, minRead: Int = 64): Int {
        val maxFromDescriptor = reports
            .filter { it.kind == ReportKind.INPUT }
            .maxOfOrNull { it.bytes + (if (it.id != 0) 1 else 0) } ?: 0
        return maxOf(maxFromDescriptor, endpointMaxPacketSize, minRead)
    }

    /**
     * The HID interface to talk to: one with interrupt IN and OUT endpoints first (the vendor control interface;
     * the consumer-control one only has IN), then one with IN, then any; ties go to the higher interface number
     * (vendor interfaces come last on these dongles), then lower alternate setting. Null when no interface is HID.
     */
    fun choose(interfaces: List<IfaceInfo>): IfaceInfo? =
        interfaces.filter { it.usbClass == CLASS_HID }
            .maxWithOrNull(compareBy<IfaceInfo>({ rank(it) }, { it.id }, { -it.alternateSetting }))

    private fun rank(i: IfaceInfo): Int = when {
        i.hasInterruptIn && i.hasInterruptOut -> 2
        i.hasInterruptIn -> 1
        else -> 0
    }

    private class ReportAccum(
        val id: Int,
        val kind: ReportKind,
        val usagePage: Int,
        var bits: Long,
    )
}
