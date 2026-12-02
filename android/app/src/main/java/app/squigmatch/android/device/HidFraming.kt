package app.squigmatch.android.device

/** One USB interface, reduced to what choosing and framing needs (so it can be tested without Android). */
data class IfaceInfo(
    val id: Int,
    val usbClass: Int,
    val hasInterruptIn: Boolean,
    val hasInterruptOut: Boolean,
)

/**
 * Pure HID report framing and interface choice for [UsbHidTransport]. A report on the wire is the report id
 * followed by the payload; the engine's Transport splits that id off again, so Kotlin hands over `[id] + payload`.
 */
object HidFraming {
    const val CLASS_HID = 3

    // controlTransfer SET_REPORT: host-to-device | class | interface; request 0x09; value = type << 8 | id.
    const val SET_REPORT_REQUEST_TYPE = 0x21
    const val SET_REPORT_REQUEST = 0x09
    private const val REPORT_TYPE_OUTPUT = 0x02

    fun setReportValue(reportId: Int): Int = (REPORT_TYPE_OUTPUT shl 8) or (reportId and 0xFF)

    /**
     * `[reportId] + payload`, zero-padded to [size] bytes. A payload that does not fit in [size] is never
     * cut (that would corrupt a command): the report just grows to hold it.
     */
    fun frame(reportId: Int, payload: ByteArray, size: Int): ByteArray {
        val out = ByteArray(maxOf(size, payload.size + 1))
        out[0] = reportId.toByte()
        payload.copyInto(out, 1)
        return out
    }

    /** The first [count] bytes the device sent (id + payload), or null when nothing arrived (a timeout or error). */
    fun received(buffer: ByteArray, count: Int): ByteArray? =
        if (count <= 0) null else buffer.copyOf(minOf(count, buffer.size))

    /**
     * The HID interface to talk to: one with interrupt IN and OUT endpoints first (the vendor control interface;
     * the consumer-control one only has IN), then one with IN, then any; ties go to the higher interface number
     * (vendor interfaces come last on these dongles). Null when no interface is HID.
     */
    fun choose(interfaces: List<IfaceInfo>): IfaceInfo? =
        interfaces.filter { it.usbClass == CLASS_HID }
            .maxWithOrNull(compareBy<IfaceInfo>({ rank(it) }, { it.id }))

    private fun rank(i: IfaceInfo): Int = when {
        i.hasInterruptIn && i.hasInterruptOut -> 2
        i.hasInterruptIn -> 1
        else -> 0
    }
}
