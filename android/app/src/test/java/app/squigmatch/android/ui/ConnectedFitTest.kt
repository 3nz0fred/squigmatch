package app.squigmatch.android.ui

import app.squigmatch.shared.match.deviceLabel
import app.squigmatch.shared.match.deviceName
import app.squigmatch.shared.match.deviceOptions
import app.squigmatch.shared.match.sendLabel

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.android.device.AttachedDevice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectedFitTest {
    private fun device(
        key: String = "2972:0104:KA15",
        supported: Boolean = true,
        writable: Boolean = true,
        permitted: Boolean = true,
        raw: String = """{"vid":10610}""",
        btAddress: String? = null,
        connected: Boolean? = null,
    ) = AttachedDevice(
        usb = null, name = "/dev/bus/usb/001/002", permitted = permitted, raw = raw,
        info = DeviceInfoDto(key = key, model = "KA15", supported = supported, slots = listOf(DeviceSlotDto(1, "Slot 1", writable))),
        btAddress = btAddress, connected = connected,
    )

    @Test
    fun aPairedBluetoothDeviceThatIsSwitchedOffIsNotOffered() {
        assertNull(connectedOffer(device(btAddress = "AA:BB:CC:DD:EE:01", connected = false)))
        assertEquals("2972:0104:KA15", connectedOffer(device(btAddress = "AA:BB:CC:DD:EE:01", connected = true))?.key)
        assertEquals("2972:0104:KA15", connectedOffer(device(btAddress = "AA:BB:CC:DD:EE:01", connected = null))?.key)   // unknown: benefit of the doubt
        assertEquals("2972:0104:KA15", connectedOffer(device(connected = false))?.key)      // the flag means nothing for USB
    }

    @Test
    fun aSupportedWritableDeviceIsOffered() {
        val o = connectedOffer(device())
        assertEquals("2972:0104:KA15", o?.key)
        assertEquals("""{"vid":10610}""", o?.raw)
    }

    @Test
    fun unsupportedReadOnlyOrUnreadableDevicesAreNotOffered() {
        assertNull(connectedOffer(null))
        assertNull(connectedOffer(device(supported = false)))
        assertNull(connectedOffer(device(writable = false)))
        assertNull(connectedOffer(device(permitted = false, raw = "")))
        assertNull(connectedOffer(device(raw = "")))
    }

    @Test
    fun aDeviceThatBecomesReadOnlyOrGoesIsTheSameAsNoneForTheEffect() {
        // The effect is keyed on the offer's key: key -> null (clear), null -> key (offer), same key -> nothing to send.
        val keys = listOf(device(), device(), device(writable = false), null, device(key = "other")).map { connectedOffer(it)?.key }
        assertEquals(listOf("2972:0104:KA15", "2972:0104:KA15", null, null, "other"), keys)
        assertEquals(listOf("2972:0104:KA15", null, "other"), keys.fold(emptyList<String?>()) { acc, k -> if (acc.isNotEmpty() && acc.last() == k) acc else acc + k })
    }

    @Test
    fun theSendButtonSaysDeviceOnlyForTheConnectedEntry() {
        assertEquals("Send to device", sendLabel(true))
        assertEquals("Send to DAC", sendLabel(false))
    }

    @Test
    fun aHandOffGoesOnlyToTheDeviceItWasAskedFor() {
        assertTrue(sameDevice(null, null))
        assertTrue(sameDevice("2972:0104:KA15", device()))
        assertFalse(sameDevice("2972:0104:KA15", device(key = "other")))
        assertFalse(sameDevice("2972:0104:KA15", null))
    }

    @Test
    fun theConnectedEntryIsLabelledAndAlwaysSavedByItsPlainName() {
        val engine = listOf("KA15", "Equalizer APO", "Generic")
        assertEquals(listOf("KA15 (connected)", "Equalizer APO", "Generic"), deviceOptions(engine, "KA15"))
        assertEquals(engine, deviceOptions(engine, null))
        assertEquals("KA15 (connected)", deviceLabel("KA15", "KA15"))
        assertEquals("Generic", deviceLabel("Generic", "KA15"))
        assertEquals("KA15", deviceName("KA15 (connected)"))
        assertEquals("Generic", deviceName("Generic"))
    }

    @Test
    fun aHandOffForAConnectedDeviceThatWentIsNeverStarted() {
        assertFalse(sameDevice(NO_DEVICE, device()))
        assertFalse(sameDevice(NO_DEVICE, null))
    }
}
