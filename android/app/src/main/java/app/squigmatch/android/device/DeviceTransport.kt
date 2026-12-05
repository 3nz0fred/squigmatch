package app.squigmatch.android.device

/**
 * What the engine's `_KotlinTransport` (bridge.py) calls on a device connection: USB HID ([UsbHidTransport]) and the
 * Bluetooth GAIA links ([BleGaiaTransport], [SppGaiaTransport]) all implement it, so the engine can't tell them apart.
 * Names and signatures are the contract with Python: `write(int, byte[])`, `read(int): byte[]?`, `close()`.
 */
interface DeviceTransport {
    /** Sends one report/command: [payload] with report id [reportId] (always 0 on Bluetooth). */
    fun write(reportId: Int, payload: ByteArray)

    /** The next input as `[reportId] + payload`, or null when none arrives within [timeoutMs]. */
    fun read(timeoutMs: Int): ByteArray?

    fun close()
}
