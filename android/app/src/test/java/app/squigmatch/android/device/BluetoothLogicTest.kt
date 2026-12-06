package app.squigmatch.android.device

import app.squigmatch.android.DeviceInfoDto
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BluetoothLogicTest {
    private fun bytes(hex: String) = hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    /** The real BTR17 reply to get_user_eq_set_configuration: header ff 03 00 48, vendor 001d, command 0b05, 72 payload bytes. */
    private fun realReply(): ByteArray =
        bytes("ff 03 00 48 00 1d 0b 05") + ByteArray(0x48) { (it + 1).toByte().let { b -> if (b == 0xFF.toByte()) 0 else b } }

    @Test
    fun frameSizeIsEightPlusLengthPlusChecksum() {
        assertEquals(80, GaiaFrameSplitter.frameSize(0, 0x48))
        assertEquals(81, GaiaFrameSplitter.frameSize(1, 0x48))
        assertEquals(8, GaiaFrameSplitter.frameSize(0, 0))
    }

    @Test
    fun aWholeFrameComesOutAtOnce() {
        val frame = realReply()
        val out = GaiaFrameSplitter().feed(frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun aFrameSplitAcrossChunksWaitsForTheRest() {
        val frame = realReply()
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(frame.copyOfRange(0, 3)).isEmpty())          // not even a whole header
        assertTrue(s.feed(frame.copyOfRange(3, 40)).isEmpty())
        assertEquals(40, s.pending)
        val out = s.feed(frame.copyOfRange(40, frame.size))
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
        assertEquals(0, s.pending)
    }

    @Test
    fun byteAtATimeStillGivesTheFrame() {
        val frame = realReply()
        val s = GaiaFrameSplitter()
        val all = frame.flatMap { s.feed(byteArrayOf(it)) }
        assertEquals(1, all.size)
        assertArrayEquals(frame, all[0])
    }

    @Test
    fun concatenatedFramesAreSeparated() {
        val a = realReply()
        val b = bytes("ff 03 00 02 00 1d 0b 00 00 01")   // len 2, no checksum: 10 bytes
        val c = bytes("ff 01 00 01 00 0a 83 00 00")       // a GAIA v1 frame, len 1: 9 bytes
        val s = GaiaFrameSplitter()
        val out = s.feed(a + b + c.copyOfRange(0, 5))
        assertEquals(2, out.size)
        assertArrayEquals(a, out[0])
        assertArrayEquals(b, out[1])
        val rest = s.feed(c.copyOfRange(5, c.size))
        assertEquals(1, rest.size)
        assertArrayEquals(c, rest[0])
    }

    @Test
    fun theChecksumFlagAddsOneByte() {
        val frame = bytes("ff 03 01 02 00 1d 0b 00 aa bb cc")   // flags 1, len 2: 8 + 2 + 1 = 11 bytes
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(frame.copyOfRange(0, 10)).isEmpty())   // the checksum byte is still missing
        val out = s.feed(frame.copyOfRange(10, 11))
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun bytesBeforeTheSyncByteAreDropped() {
        val frame = bytes("ff 03 00 00 00 1d 0b 00")
        val out = GaiaFrameSplitter().feed(bytes("00 12 34") + frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun onlyTheLengthGivenIsUsedFromAChunk() {
        val frame = bytes("ff 03 00 00 00 1d 0b 00")
        val chunk = frame + bytes("ff ff ff")
        val s = GaiaFrameSplitter()
        val out = s.feed(chunk, frame.size)
        assertEquals(1, out.size)
        assertEquals(0, s.pending)
    }

    @Test
    fun noiseWithoutSyncIsDiscarded() {
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(bytes("01 02 03")).isEmpty())
        assertEquals(0, s.pending)
    }

    // ------------------------------------------------------------------ transport selection

    private fun info(bt: String, supported: Boolean = true, audio: Boolean = false) =
        DeviceInfoDto(supported = supported, bt = bt, address = "40:ED:98:1D:47:BF", needsAudio = audio)

    @Test
    fun theTransportFollowsTheBtField() {
        assertEquals(BtKind.BLE, btKindOf("ble"))
        assertEquals(BtKind.SPP, btKindOf("spp"))
        assertEquals(BtKind.SPP, btKindOf("SPP"))
        assertNull(btKindOf(""))
        assertNull(btKindOf("usb"))
    }

    @Test
    fun aBluetoothTargetNeedsASupportedDeviceAnAddressAndAChannel() {
        val ble = btTargetOf(info("ble", audio = true), "40:ED:98:1D:47:BF")
        assertEquals(BtTarget("40:ED:98:1D:47:BF", BtKind.BLE, true), ble)
        assertEquals(BtTarget("AA:BB", BtKind.SPP, false), btTargetOf(info("spp"), "AA:BB"))
        assertNull(btTargetOf(info("ble", supported = false), "AA:BB"))   // BTR11: listed, never opened
        assertNull(btTargetOf(info(""), "AA:BB"))
        assertNull(btTargetOf(info("ble"), null))
        assertNull(btTargetOf(info("ble"), ""))
        assertNotNull(ble)
    }

    @Test
    fun theListNameCannotClashWithAUsbDeviceName() {
        assertEquals("bt:40:ed:98:1d:47:bf", btListName("40:ED:98:1D:47:BF"))
        assertTrue(btListName("AA:BB").startsWith("bt:"))
        assertEquals("Bluetooth 40:ED:98:1D:47:BF", bluetoothIdText("40:ED:98:1D:47:BF"))
    }

    @Test
    fun theBluetoothPermissionIsOnlyAskedForOnAndroid12AndUp() {
        assertTrue(needsBluetoothPermission(31, false))
        assertTrue(needsBluetoothPermission(36, false))
        assertFalse(needsBluetoothPermission(31, true))
        assertFalse(needsBluetoothPermission(30, false))
        assertFalse(needsBluetoothPermission(24, false))
    }

    @Test
    fun bluetoothDevicesAreListedOnlyWhenOptedInAndAllowed() {
        assertTrue(bluetoothActive(true, 34, true))
        assertFalse(bluetoothActive(false, 34, true))
        assertFalse(bluetoothActive(true, 34, false))
        assertTrue(bluetoothActive(true, 28, false))   // install-time permission on Android 11 and older
    }

    @Test
    fun gattAuthenticationFailuresExplainThePairing() {
        assertTrue(gattStatusText(5)!!.contains("pairing"))
        assertTrue(gattStatusText(15)!!.contains("pairing"))
        assertNotNull(gattStatusText(133))
        assertNull(gattStatusText(0))
    }
}
