package app.squigmatch.android.device

import app.squigmatch.shared.device.DacOptionDto
import app.squigmatch.shared.device.DacSpecDto

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Device EQ page's rules that came over from the desktop: names, DAC choices, undo text, tiles, legend. */
class DeviceParityTest {
    private val info = DeviceInfoDto(
        slots = listOf(DeviceSlotDto(1, "USER1", true), DeviceSlotDto(2, "USER2", true), DeviceSlotDto(9, "Bass", false)),
        disabledSlot = 160,
    )

    @Test
    fun slotNamesAreTrimmedCollapsedAndCapped() {
        assertEquals("Late night", cleanSlotName("  Late   night \n"))
        assertEquals("", cleanSlotName("   "))
        assertEquals(SLOT_NAME_MAX, cleanSlotName("x".repeat(100)).length)
        assertEquals("ab", cleanSlotName("ab" + " ".repeat(5)))
    }

    @Test
    fun theOwnNameWinsAndBlankFallsBack() {
        assertEquals("Late night", slotLabelOf(info, mapOf(1 to "Late night"), 1))
        assertEquals("USER2", slotLabelOf(info, mapOf(2 to "  "), 2))
        assertEquals("EQ off", slotLabelOf(info, emptyMap(), 160))
        assertEquals("slot 77", slotLabelOf(info, emptyMap(), 77))
    }

    private val specs = mapOf(
        "filter" to DacSpecDto("DAC filter", (1..5).map { DacOptionDto(JsonPrimitive(it), "Filter $it") }),
        "gain_mode" to DacSpecDto("Gain mode", listOf(DacOptionDto(JsonPrimitive(0), "Mode 0"), DacOptionDto(JsonPrimitive(1), "Mode 1"))),
    )

    @Test
    fun knownDacSettingsGetLabelsAndChoices() {
        val rows = dacRows(JsonObject(mapOf("filter" to JsonPrimitive(3), "gain_mode" to JsonPrimitive(1))), specs)
        assertEquals("DAC filter", rows[0].label)
        assertEquals(5, rows[0].choices.size)
        assertEquals("Filter 3", rows[0].choices[rows[0].selected].label)
        assertEquals("3", rows[0].choices[rows[0].selected].valueJson)
        assertEquals("Mode 1", rows[1].choices[rows[1].selected].label)
    }

    @Test
    fun anUnknownSettingKeepsItsNameAndValue() {
        val row = dacRows(JsonObject(mapOf("tone" to JsonPrimitive("warm"))), specs).single()
        assertEquals("tone", row.label)
        assertEquals(listOf("warm"), row.choices.map { it.label })
        assertEquals("\"warm\"", row.choices[row.selected].valueJson)
    }

    @Test
    fun aValueOutsideTheChoicesIsAddedAndSelected() {
        val row = dacRows(JsonObject(mapOf("filter" to JsonPrimitive(9))), specs).single()
        assertEquals(6, row.choices.size)
        assertEquals("9", row.choices[row.selected].label)
    }

    @Test
    fun aFloatValueMatchesAnIntegerChoice() {
        val row = dacRows(JsonObject(mapOf("filter" to JsonPrimitive(2.0))), specs).single()
        assertEquals(5, row.choices.size)
        assertEquals("Filter 2", row.choices[row.selected].label)
    }

    @Test
    fun dacLabelsParseFromTheBridge() {
        val text = """{"filter":{"label":"DAC filter","options":[{"value":1,"label":"Filter 1"}]}}"""
        val got = Engine.json.decodeFromString<Map<String, DacSpecDto>>(text)
        assertEquals("Filter 1", got.getValue("filter").options.single().label)
    }

    @Test
    fun namesParseFromTheBridge() {
        assertEquals(mapOf(7 to "Late night"), Engine.json.decodeFromString<Map<Int, String>>("""{"7":"Late night"}"""))
    }

    @Test
    fun undoSaysWhatItUndoes() = assertEquals("Undo: switch back to USER1", undoLabel("switch back to USER1"))

    @Test
    fun unsupportedDevicesAreMarkedInTheList() {
        assertEquals("FiiO KA15", devicePickerLabel("FiiO KA15", true))
        assertEquals("Mystery (not supported)", devicePickerLabel("Mystery", false))
    }

    @Test
    fun showAllShortcutOnlyWhenNothingIsListedAndFiltered() {
        assertTrue(showAllShortcut(scanned = true, showAll = false, listed = 0))
        assertFalse(showAllShortcut(scanned = false, showAll = false, listed = 0))
        assertFalse(showAllShortcut(scanned = true, showAll = true, listed = 0))
        assertFalse(showAllShortcut(scanned = true, showAll = false, listed = 2))
    }

    @Test
    fun tilesShowDashesForAnUnreadSlot() {
        assertEquals(StatTiles("–", "–", "–"), statTiles(null, null, null))
        assertEquals(StatTiles("−3.0 dB", "10", "USER1"), statTiles(10 to -3.0, 1, "USER1"))
        assertEquals("5", statTiles(null, 5, null).active)
    }

    @Test
    fun theEditorNoteIsOnlyThereWhenBandsAreLost() {
        assertNull(editorDropNote(emptyList()))
        assertNull(editorDropNote(listOf(" ")))
        assertEquals("a b", editorDropNote(listOf("a", "b")))
    }

    private fun legend(shown: Int?, active: Int?, compare: Set<Int>, curves: Set<Int> = setOf(1, 2, 3, 4)) =
        legendEntries(shown, active, compare, { "S$it" }, { it in curves })

    @Test
    fun legendListsShownThenActiveThenCompared() {
        val l = legend(shown = 1, active = 2, compare = setOf(4, 3))
        assertEquals(listOf("S1", "S2 (active)", "S3", "S4"), l.map { it.label })
        assertEquals(listOf(LegendKind.SHOWN, LegendKind.ACTIVE, LegendKind.COMPARED, LegendKind.COMPARED), l.map { it.kind })
    }

    @Test
    fun legendDoesNotRepeatTheShownOrActiveSlotAsCompared() {
        val l = legend(shown = 1, active = 2, compare = setOf(1, 2, 3))
        assertEquals(listOf(1, 2, 3), l.map { it.slot })
        assertEquals(listOf(1), legend(shown = 1, active = 1, compare = setOf(1)).map { it.slot })
    }

    @Test
    fun legendSkipsSlotsWithoutACurve() {
        val l = legend(shown = 1, active = 2, compare = setOf(3), curves = setOf(1))
        assertEquals(listOf(1), l.map { it.slot })
    }

    @Test
    fun unifiedPostOpDtosAndHistoryDeserializeFromBridge() {
        val readJson = """{"slot":162,"eq":{"preamp":-3.0,"bands":[{"type":"LPQ","fc":8000.0,"gain":0.0,"q":0.7,"enabled":true}]},"pregain":-3.0,"freqs":[20.0],"curve_db":[-0.1],"dac":{"filter":1},"slots":[{"id":160,"name":"USER1","writable":true}],"disabled_slot":240}"""
        val read = Engine.json.decodeFromString<HwReadDto>(readJson)
        assertEquals(162, read.slot)
        assertEquals(240, read.disabledSlot)
        assertEquals(listOf(160), read.slots.map { it.id })
        assertEquals("LPQ", read.eq.bands.single().type)
        assertEquals("1", read.dac["filter"].toString())

        val write = Engine.json.decodeFromString<HwWriteDto>("""{"backup":"/tmp/b.json","verified":true,"diffs":[],"warnings":[],"slot":160,"pregain":1.5,"slots":[{"id":160,"name":"USER1","writable":true}],"disabled_slot":240}""")
        assertTrue(write.verified)
        assertEquals(160, write.slot)
        assertEquals(1.5, write.pregain)
        assertEquals(240, write.disabledSlot)

        val restore = Engine.json.decodeFromString<HwRestoreDto>("""{"restored":"/tmp/b.json","slot":160,"verified":true,"active":162,"disabled_slot":240}""")
        assertEquals(162, restore.active)
        assertEquals(240, restore.disabledSlot)

        val sel = Engine.json.decodeFromString<HwSlotDto>("""{"slot":161,"disabled_slot":240}""")
        assertEquals(161, sel.slot)

        val en = Engine.json.decodeFromString<HwEnableDto>("""{"enabled":false,"slot":240,"disabled_slot":240}""")
        assertFalse(en.enabled)
        assertEquals(240, en.disabledSlot)

        val hist = Engine.json.decodeFromString<List<EqHistoryEntryDto>>(
            """[{"id":"h1","label":"IE600 → KA15","source":"device_write","created":"2026-12-15T10:00:00","band_count":2,"preamp":-2.0,"eq":{"preamp":-2.0,"bands":[]}}]""",
        )
        assertEquals("h1", hist.single().id)
        assertEquals("device_write", hist.single().source)
        assertEquals(2, hist.single().bandCount)
    }
}
