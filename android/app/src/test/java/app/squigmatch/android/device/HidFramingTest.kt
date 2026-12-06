package app.squigmatch.android.device

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HidFramingTest {
    @Test
    fun framePutsTheIdFirstAndPadsWithZeros() {
        val out = HidFraming.frame(7, byteArrayOf(0xAA.toByte(), 1, 2), 8)
        assertArrayEquals(byteArrayOf(7, 0xAA.toByte(), 1, 2, 0, 0, 0, 0), out)
    }

    @Test
    fun frameNeverCutsALongPayload() {
        val out = HidFraming.frame(0x4B, ByteArray(10) { 1 }, 8)
        assertEquals(11, out.size)
        assertEquals(0x4B, out[0].toInt())
        assertEquals(1, out[10].toInt())
    }

    @Test
    fun frameOfAnEmptyPayloadIsTheIdAndPadding() {
        assertArrayEquals(byteArrayOf(2, 0, 0), HidFraming.frame(2, byteArrayOf(), 3))
    }

    @Test
    fun receivedKeepsOnlyWhatArrived() {
        val buf = byteArrayOf(7, 1, 2, 3, 0, 0)
        assertArrayEquals(byteArrayOf(7, 1, 2, 3), HidFraming.received(buf, 4))
        assertEquals(6, HidFraming.received(buf, 99)!!.size)
        assertNull(HidFraming.received(buf, 0))
        assertNull(HidFraming.received(buf, -1))  // a timeout or error
    }

    @Test
    fun setReportValueIsOutputTypeAndId() {
        assertEquals(0x0207, HidFraming.setReportValue(7))
        assertEquals(0x0200, HidFraming.setReportValue(0))
        assertEquals(0x02FF, HidFraming.setReportValue(0x1FF))
    }

    @Test
    fun choosePrefersTheVendorInterfaceWithBothEndpoints() {
        val list = listOf(
            IfaceInfo(0, 1, hasInterruptIn = false, hasInterruptOut = false),  // audio control
            IfaceInfo(2, 3, hasInterruptIn = true, hasInterruptOut = false),   // consumer HID
            IfaceInfo(3, 3, hasInterruptIn = true, hasInterruptOut = true),    // vendor HID
        )
        assertEquals(3, HidFraming.choose(list)!!.id)
    }

    @Test
    fun chooseFallsBackToInOnlyThenAnyHid() {
        assertEquals(
            1,
            HidFraming.choose(listOf(IfaceInfo(0, 3, false, false), IfaceInfo(1, 3, true, false), IfaceInfo(2, 1, true, true)))!!.id,
        )
        assertEquals(4, HidFraming.choose(listOf(IfaceInfo(0, 3, false, false), IfaceInfo(4, 3, false, false)))!!.id)
    }

    @Test
    fun chooseTakesTheHigherInterfaceWhenTwoVendorOnesLookAlike() {
        // Retro Nano (0A12:4007): interface 2 has vendor page 0xFFA0 and rejects the FiiO reports, interface 3 has
        // 0xFF00 and answers them. Both have IN and OUT endpoints, so the tie-break (higher interface number) must
        // land on 3, whatever order Android lists them in.
        val two = IfaceInfo(2, 3, hasInterruptIn = true, hasInterruptOut = true)
        val three = IfaceInfo(3, 3, hasInterruptIn = true, hasInterruptOut = true)
        assertEquals(3, HidFraming.choose(listOf(two, three))!!.id)
        assertEquals(3, HidFraming.choose(listOf(three, two))!!.id)
    }

    @Test
    fun chooseIsNullWithoutHid() {
        assertNull(HidFraming.choose(listOf(IfaceInfo(0, 1, true, true))))
        assertNull(HidFraming.choose(emptyList()))
    }
}
