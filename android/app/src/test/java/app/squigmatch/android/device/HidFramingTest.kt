package app.squigmatch.android.device

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HidFramingTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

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
    fun frameWithReportIdZeroOmitsTheIdByte() {
        val out = HidFraming.frame(0, byteArrayOf(0xAA.toByte(), 1, 2), 8)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 1, 2, 0, 0, 0, 0, 0), out)

        val longOut = HidFraming.frame(0, ByteArray(10) { 3 }, 8)
        assertEquals(10, longOut.size)
        assertEquals(3, longOut[0].toInt())
        assertEquals(3, longOut[9].toInt())

        assertArrayEquals(byteArrayOf(9, 8), HidFraming.frame(0, byteArrayOf(9, 8), 0))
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
    fun receivedPrependsZeroWhenReportsAreUnnumbered() {
        val buf = byteArrayOf(0xBB.toByte(), 0x0B, 0x00, 0xEE.toByte(), 0x00)
        assertArrayEquals(
            byteArrayOf(0, 0xBB.toByte(), 0x0B, 0x00, 0xEE.toByte()),
            HidFraming.received(buf, 4, numberedReports = false),
        )
        assertNull(HidFraming.received(buf, 0, numberedReports = false))
    }

    @Test
    fun setReportValueIsOutputTypeAndId() {
        assertEquals(0x0207, HidFraming.setReportValue(7))
        assertEquals(0x0200, HidFraming.setReportValue(0))
        assertEquals(0x02FF, HidFraming.setReportValue(0x1FF))
    }

    @Test
    fun parseReportDescriptorHandlesUnnumberedReportIdZero() {
        // Usage Page (Vendor 0xFF00), Usage (1), Collection (App),
        // Report Size (8), Report Count (64), Input (Data,Var,Abs), Output (Data,Var,Abs), End Collection
        val desc = bytes(
            0x06, 0x00, 0xFF,
            0x09, 0x01,
            0xA1, 0x01,
            0x75, 0x08,
            0x95, 0x40,
            0x81, 0x02,
            0x91, 0x02,
            0xC0,
        )
        val parsed = HidFraming.parseReportDescriptor(desc)
        assertEquals(2, parsed.size)
        assertEquals(HidReportInfo(0, ReportKind.INPUT, 0xFF00, 64), parsed[0])
        assertEquals(HidReportInfo(0, ReportKind.OUTPUT, 0xFF00, 64), parsed[1])
        assertFalse(HidFraming.hasNumberedInputReports(parsed))
        assertEquals(64, HidFraming.outputWireSize(parsed, 0, 32))
        assertEquals(64, HidFraming.inputBufferSize(parsed, 64))
    }

    @Test
    fun parseReportDescriptorHandlesNumberedReportsAndSizesOverMaxPacket() {
        // Report ID 7: Output 63 bytes (wire 64), Input 63 bytes (wire 64)
        // Report ID 1: Input 64 bytes (wire 65 -> exceeds 64-byte endpoint maxPacketSize)
        val desc = bytes(
            0x06, 0x00, 0xFF,
            0x85, 0x07,
            0x75, 0x08,
            0x95, 0x3F,
            0x81, 0x02,
            0x91, 0x02,
            0x85, 0x01,
            0x95, 0x40,
            0x81, 0x02,
        )
        val parsed = HidFraming.parseReportDescriptor(desc)
        assertEquals(3, parsed.size)
        assertTrue(HidFraming.hasNumberedInputReports(parsed))
        assertEquals(64, HidFraming.outputWireSize(parsed, 7, 32))
        assertEquals(32, HidFraming.outputWireSize(parsed, 99, 32))   // unknown id falls back
        assertEquals(65, HidFraming.inputBufferSize(parsed, 64))
    }

    @Test
    fun parseReportDescriptorHandlesPushPopLongItemsAndTruncation() {
        val desc = bytes(
            0x06, 0x00, 0xFF,   // usage page 0xFF00
            0x85, 0x03,         // report id 3
            0x75, 0x08,         // size 8
            0x95, 0x04,         // count 4
            0xA4,               // push
            0x85, 0x09,         // report id 9
            0x95, 0x08,         // count 8
            0xFE, 0x02, 0xAA, 0xBB, 0xCC,   // long item (tag 0xAA, 2 bytes data) -> skipped
            0x91, 0x02,         // output on id 9: 8 bytes
            0xB4,               // pop -> restores id 3, size 8, count 4
            0x81, 0x02,         // input on id 3: 4 bytes
            0x81, 0x02,         // second input on id 3: +4 bytes = 8 bytes total
            0x06, 0x01,         // truncated 2-byte item at end -> ignored cleanly
        )
        val parsed = HidFraming.parseReportDescriptor(desc)
        assertEquals(
            listOf(
                HidReportInfo(9, ReportKind.OUTPUT, 0xFF00, 8),
                HidReportInfo(3, ReportKind.INPUT, 0xFF00, 8),
            ),
            parsed,
        )
    }

    @Test
    fun emptyDescriptorFallsBackToLegacyDefaults() {
        assertTrue(HidFraming.hasNumberedInputReports(emptyList()))
        assertEquals(64, HidFraming.outputWireSize(emptyList(), 7, 64))
        assertEquals(64, HidFraming.inputBufferSize(emptyList(), 64))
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
    fun chooseSelectsAlternateSettingWithEndpoints() {
        val alt0 = IfaceInfo(3, 3, hasInterruptIn = false, hasInterruptOut = false, alternateSetting = 0)
        val alt1 = IfaceInfo(3, 3, hasInterruptIn = true, hasInterruptOut = true, alternateSetting = 1)
        val chosen = HidFraming.choose(listOf(alt0, alt1))!!
        assertEquals(3, chosen.id)
        assertEquals(1, chosen.alternateSetting)
    }

    @Test
    fun chooseIsNullWithoutHid() {
        assertNull(HidFraming.choose(listOf(IfaceInfo(0, 1, true, true))))
        assertNull(HidFraming.choose(emptyList()))
    }
}
