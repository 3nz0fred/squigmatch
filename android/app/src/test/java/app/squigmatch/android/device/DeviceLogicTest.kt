package app.squigmatch.android.device

import app.squigmatch.shared.device.HwKnownDto
import app.squigmatch.shared.device.HwPlanDto
import app.squigmatch.shared.device.KnownSlotDto

import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceLogicTest {
    private fun slots(vararg ids: Int) = ids.map { DeviceSlotDto(it, "slot $it", writable = true) }

    @Test
    fun hidingSlotsNeverGoesBackToTheScansOlderIds() {
        assertEquals(slots(160, 161, 162), slotsWithout(slots(160, 161, 162), slots(7, 8, 9), emptyList()))
        assertEquals(slots(160, 162), slotsWithout(slots(160, 161, 162), slots(7, 8, 9), listOf(161)))
        assertEquals(slots(7, 8, 9), slotsWithout(slots(7, 9), slots(7, 8, 9), emptyList()))   // un-hidden again
    }

    @Test
    fun theDialogsRestoreGoesOnlyToTheSameDevice() {
        fun device(key: String, permitted: Boolean, pid: Int = 2) = AttachedDevice(
            null, "usb/$key", permitted, "", app.squigmatch.shared.DeviceInfoDto(key = key, vid = 1, pid = pid),
        )
        val same = device("k", true)
        val unasked = device("", false)
        assertEquals(same, dialogTarget(listOf(unasked, same), "k", 1, 2))
        assertEquals(unasked, dialogTarget(listOf(device("other", true), unasked), "k", 1, 2))
        assertNull(dialogTarget(listOf(device("other", true), device("", false, pid = 9)), "k", 1, 2))
    }

    private val now = "2026-12-03T15:00:00"

    @Test
    fun stampIsTheTimeToday() = assertEquals("14:02", stampText("2026-12-03T14:02:11", now))

    @Test
    fun stampHasTheDateOnOtherDays() = assertEquals("01 Dec 09:30", stampText("2026-12-01T09:30:00", now))

    @Test
    fun stampOfGarbageIsEmpty() {
        assertEquals("", stampText("", now))
        assertEquals("", stampText("not a time at all", now))
    }

    private fun known(source: String, saved: String = "2026-12-03T14:02:11") = KnownSlotDto(7, saved = saved, source = source)

    @Test
    fun activeCaptionNamesTheReadTime() = assertEquals("Active · read 14:02", slotCaption(true, "14:02", true, null, now))

    @Test
    fun activeWithoutReadTimeIsJustActive() = assertEquals("Active", slotCaption(true, null, true, null, now))

    @Test
    fun rememberedCaptionsFollowTheSource() {
        assertEquals("Remembered from your write at 14:02", slotCaption(false, null, true, known("written"), now))
        assertEquals("Remembered from your restore at 14:02", slotCaption(false, null, true, known("restored"), now))
        assertEquals("Last read at 14:02", slotCaption(false, null, true, known("read"), now))
    }

    @Test
    fun unknownSlotSaysSo() = assertEquals("Not read yet — activate it to read it", slotCaption(false, null, true, null, now))

    @Test
    fun activeSlotWithoutALiveReadFallsBackToMemory() =
        assertEquals("Last read at 14:02", slotCaption(true, null, false, known("read"), now))

    @Test
    fun bandsSummaryUsesATypographicMinus() {
        assertEquals("10 bands · −3.0 dB", bandsSummary(10, -3.0))
        assertEquals("1 band · +0.0 dB", bandsSummary(1, 0.0))
    }

    @Test
    fun hzTextSwitchesToKilohertz() {
        assertEquals("8.5 kHz", hzText(8500.0))
        assertEquals("1 kHz", hzText(1000.0))
        assertEquals("250 Hz", hzText(250.0))
    }

    @Test
    fun planTexts() {
        assertEquals("Ready to write", planHeading(true, "KA15"))
        assertEquals("Fitted to the KA15's limits", planHeading(false, "KA15"))
        assertEquals("Within 0.4 dB on average, worst 1.2 dB at 8.5 kHz", planSummary(0.4, 1.2, 8500.0))
        assertEquals("The device stores this EQ exactly as it is.", planSummary(0.0, 0.01, 1000.0))
    }

    @Test
    fun slotNumbersCountOnlyWritableSlots() {
        val slots = listOf(DeviceSlotDto(1, "Jazz", false), DeviceSlotDto(7, "USER1", true), DeviceSlotDto(8, "USER2", true))
        assertEquals("", slotNumber(slots, 1))
        assertEquals("01", slotNumber(slots, 7))
        assertEquals("02", slotNumber(slots, 8))
    }

    private fun entry(key: String, text: String) = UndoEntry(key, text, UndoAction.GoBackTo(text.length))

    @Test
    fun undoStackKeepsTheNewestTwenty() {
        var s = UndoStack()
        for (i in 1..25) s = s.push(entry("a", "step$i"))
        assertEquals(20, s.entries.size)
        assertEquals("step6", s.entries.first().text)
        assertEquals("step25", s.top("a")?.text)
    }

    @Test
    fun undoTopIsPerDeviceAndWithoutRemovesOnlyThatEntry() {
        val a1 = entry("a", "first")
        val b1 = entry("b", "other device")
        val a2 = entry("a", "second")
        var s = UndoStack().push(a1).push(b1).push(a2)
        assertEquals(a2, s.top("a"))
        assertEquals(b1, s.top("b"))
        assertNull(s.top("c"))
        s = s.without(a2)
        assertEquals(a1, s.top("a"))
        assertEquals(b1, s.top("b"))
        assertEquals(2, s.entries.size)
    }

    @Test
    fun withoutAnUnknownEntryChangesNothing() {
        val s = UndoStack().push(entry("a", "x"))
        assertEquals(s, s.without(entry("a", "y")))
    }

    @Test
    fun backToTextNamesTheSlotOrTheOffState() {
        assertEquals("switch back to USER1", backToText(7, 0, { "USER1" }))
        assertEquals("turn the EQ back off", backToText(0, 0, { "EQ off" }))
        assertEquals("switch back to USER1", backToText(7, null, { "USER1" }))
    }

    private val a = DeviceSig("/dev/1", true, "{}", true)
    private val mouse = DeviceSig("/dev/2", true, "{}", false)

    @Test
    fun anUnchangedScanIsTheSame() {
        assertTrue(sameDevices(listOf(a, mouse), listOf(a, mouse)))
        assertFalse(sameDevices(listOf(a), listOf(a, mouse)))
        assertFalse(sameDevices(listOf(a), listOf(a.copy(permitted = false))))
    }

    @Test
    fun nonAudioDevicesAreHiddenUnlessShowAll() {
        assertEquals(listOf(a), visibleDevices(listOf(a, mouse), false))
        assertEquals(listOf(a, mouse), visibleDevices(listOf(a, mouse), true))
    }

    @Test
    fun undoStackIsImmutable() {
        val s = UndoStack()
        s.push(entry("a", "x"))
        assertTrue(s.entries.isEmpty())
    }

    @Test
    fun flatEqIsOneZeroDbPeakAtOneKilohertz() {
        val eq = flatEqDocument()
        assertEquals(1, eq.bands.size)
        assertEquals("PK", eq.bands[0].type)
        assertEquals(1000.0, eq.bands[0].fc)
        assertEquals(0.0, eq.bands[0].gain)
        assertEquals(0.0, eq.preamp)
    }

    @Test
    fun planAndKnownJsonParse() {
        val plan = Engine.json.decodeFromString(
            HwPlanDto.serializer(),
            """{"eq":{"preamp":-2.0,"bands":[{"type":"PK","fc":100.0,"gain":3.0,"q":1.0,"enabled":true}],"warnings":[]},
               "warnings":[],"method":"refit","reasons":["a","b"],"rms_db":0.4,"max_db":1.2,"max_at_hz":8500.0,
               "exact":false,"freqs":[20.0,21.0],"original_db":[0.0,0.1],"device_db":[0.0,0.2]}""",
        )
        assertEquals("refit", plan.method)
        assertEquals(2, plan.reasons.size)
        assertEquals(0.4, plan.rmsDb)
        assertEquals(8500.0, plan.maxAtHz)
        assertFalse(plan.exact)
        assertEquals(listOf(0.0, 0.2), plan.deviceDb)
        assertEquals(1, plan.eq.bands.size)

        val k = Engine.json.decodeFromString(
            HwKnownDto.serializer(),
            """{"freqs":[20.0],"slots":[{"slot":7,"eq":{"preamp":0.0,"bands":[]},"pregain":-1.5,
               "saved":"2026-12-03T14:02:11","source":"written","curve_db":[0.5]}]}""",
        )
        assertEquals(7, k.slots.single().slot)
        assertEquals("written", k.slots.single().source)
        assertEquals(-1.5, k.slots.single().pregain)
        assertEquals(listOf(0.5), k.slots.single().curveDb)
    }
}
