package app.squigmatch.desktop

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import app.squigmatch.desktop.EditorKeysTest.Window
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The colour editor's names and sliders, and what the window itself wires into the EQ editor. */
@OptIn(InternalComposeUiApi::class)
class EditorReviewFixesTest {
    private val saves = mutableListOf<List<Any?>>()
    private val long = "Bedroom blue for the late evenings"

    private fun colours(vararg saved: String, scheme: String = "Ocean"): (String, List<Any?>) -> String = { fn, args ->
        if (fn == "band_colours_save") saves += args
        val names = listOf("Sunrise", "Ocean") + saved + "Custom"
        if (fn == "band_colours_preview") "{}"
        else """{"scheme":"$scheme","names":[${names.joinToString { "\"$it\"" }}],""" +
            """"stops":{${names.joinToString { "\"$it\":[\"#1D4ED8\",\"#445566\"]" }}},"editing":["#1D4ED8","#445566"]}"""
    }

    @Test fun aNewSchemeGetsAFreeNameAndReplacingAnotherTakesASecondPress() = Window(colours("My colours")).use { w ->
        w.settle()
        w.click("Edit colours\u2026")
        assertEquals("My colours 2", w.typed("Name"))
        w.type("Name", "My colours")
        w.click("Save")
        assertEquals(0, saves.size, "asked first")
        w.click("Replace?")
        assertEquals("My colours", saves.single()[0])
    }

    @Test fun theSchemeTheEditorWasOpenedOnIsSavedAtOnce() = Window(colours("Mine", scheme = "Mine")).use { w ->
        w.settle()
        w.click("Edit colours\u2026")
        w.click("Save")
        assertEquals("Mine", saves.single()[0])
    }

    @Test fun aColourMadeGreyKeepsItsHue() = Window(colours()).use { w ->
        w.settle()
        w.click("Edit colours\u2026")
        w.slide("Saturation", 0f)
        w.slide("Saturation", 0.8f)
        val back = w.typed("Colour 1")
        assertEquals(true, back.substring(5).toInt(16) > back.substring(1, 3).toInt(16), "still blue, was $back")
        w.slide("Saturation", 0f)
        w.slide("Hue", 120f)
        w.slide("Saturation", 0.8f)
        val green = w.typed("Colour 1")
        assertEquals(true, green.substring(3, 5).toInt(16) > green.substring(5).toInt(16), "the hue picked while grey, was $green")
    }

    @Test fun aLongSchemeNameIsShownWholeInATooltip() = Window(colours(long)).use { w ->
        w.settle()
        assertEquals(1, w.texts(long))
        assertEquals(true, w.tooltipShows(long))
    }

    private fun state(bandCap: Int): String {
        val s = fittedState(connected = null, kind = "iem")
        return EngineJson.json.encodeToString(EngineState.serializer(), s.copy(settings = s.settings.copy(bandCap = bandCap)))
    }

    @Test fun theEditorsLimitsFollowADeviceChangeOnTheMatchTab() {
        var cap = 5
        Window({ fn, _ -> when (fn) { "load_index" -> """{"count":1}"""; "progress" -> ""; "search", "browse_brands", "target_curves", "target_curve_list" -> "[]"; else -> state(cap) } }, initialTab = 0).use { w ->
            w.settle()
            assertEquals(5, w.eq.ui.value.deviceLimits.maxBands)
            cap = 8
            w.iem.setDevice("Another")
            w.settle()
            assertEquals(8, w.eq.ui.value.deviceLimits.maxBands)
        }
    }

    @Test fun theUndoKeysLeaveTheEqAloneOnOtherTabs() = Window().use { w ->
        w.settle()
        w.click("Zero all gains")
        for (tab in listOf(Key.One, Key.Two, Key.Three, Key.Five, Key.Six)) {
            w.ctrl(tab)
            w.ctrl(Key.Z)
            w.ctrl(Key.Z, shift = true)
            w.ctrl(Key.Y)
            assertEquals(listOf(0.0, 0.0), w.eq.ui.value.eq.bands.map { it.gain })
        }
        w.ctrl(Key.Four)
        w.ctrl(Key.Z)
        assertEquals(listOf(6.0, -4.0), w.eq.ui.value.eq.bands.map { it.gain })
    }
}
