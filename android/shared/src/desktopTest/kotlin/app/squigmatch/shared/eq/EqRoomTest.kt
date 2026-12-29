package app.squigmatch.shared.eq

import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.firstChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What is said when bands run out, and which EQ the Device tab takes by itself. */
class EqRoomTest {
    private fun own(n: Int) = SharedEqState(List(n) { SharedEqBand("PK", 100.0 * (it + 1), 2.0, 1.0) })

    @Test fun turnIntoBandsSaysHowManyItNeeds() {
        val layer = EqLayer().withShape("w").withTone("bass", 3.0).withTone("tilt", 2.0)
        assertEquals("Needs 8 bands, 7 are free", eqBlankState().copy(layer = layer).turnRoom())
        assertNull(eqBlankState().turnRoom(), "nothing to turn")
        assertNull(eqBlankState().copy(layer = EqLayer().withTone("bass", 3.0)).turnRoom(), "it fits")
    }

    @Test fun noRoomIsSaidOnlyWhenEverySliderAtZeroIsBlocked() {
        assertEquals(0, own(11).slidersMissing(), "the one-band sliders still work")
        for (id in listOf("tilt", "low_volume")) assertEquals("Needs 2 bands, 1 is free", own(11).toneRoom(id), id)
        assertEquals(1, own(12).slidersMissing())
        assertEquals("Needs 1 band, 0 are free", own(12).toneRoom("bass"))
    }

    @Test fun aFlatEditorEqIsPassedOverWhateverItsPreamp() {
        val flat = EqDocument(-6.0, listOf(EqBandDto("PK", 100.0, 0.0, 1.0, true)))
        val fit = EqDocument(0.0, listOf(EqBandDto("PK", 100.0, 3.0, 1.0, true)))
        assertEquals("iem", firstChoice(listOf(QuickLoadSource("editor", "Editor", "", flat), QuickLoadSource("iem", "IEM", "", fit))))
    }
}
