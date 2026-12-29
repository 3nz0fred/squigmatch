package app.squigmatch.android.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.match.WriteSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PhoneDeviceMappingTest {
    private fun dev(name: String, audio: Boolean = true) = AttachedDevice(
        null, name, permitted = true, raw = "{}", info = DeviceInfoDto(key = name, product = name, supported = true), audio = audio,
    )

    @Test fun onlyListedDevicesAreOfferedAndTheHiddenCountCountsAll() {
        val ui = DeviceUi(devices = listOf(dev("dac"), dev("keyboard", audio = false)), selected = "keyboard", scanned = true)
        val phone = ui.toPhoneUi(emptyList(), null, null, "")
        assertEquals(listOf("dac"), phone.devices.map { it.name })
        assertEquals(2, phone.hiddenCount)
        assertNull(phone.device, "a hidden device is not the selected one")
    }

    @Test fun busyPlanningUndoAndTheWriteSourceComeThrough() {
        val undo = UndoStack().push(UndoEntry("dac", "switch back to USER1", UndoAction.GoBackTo(1)))
            .push(UndoEntry("other", "not this one", UndoAction.GoBackTo(2)))
        val ui = DeviceUi(devices = listOf(dev("dac")), selected = "dac", busy = "Writing…", planning = "Fitting…", undo = undo, shownSlot = 3, activeSlot = 4)
        val phone = ui.toPhoneUi(listOf(WriteSource.IemFit), WriteSource.IemFit, null, "2026-12-23T00:00:00")
        assertEquals("switch back to USER1", phone.undoText)
        assertEquals("Writing…", phone.busy)
        assertEquals("Fitting…", phone.planning)
        assertEquals(3, phone.shownSlot)
        assertEquals(4, phone.activeSlot)
        assertEquals(WriteSource.IemFit, phone.source)
    }
}
