package app.squigmatch.android.presets

import app.squigmatch.shared.presets.parseOnlineResults
import app.squigmatch.shared.presets.parsePresetList

import app.squigmatch.shared.presets.idArgOf

import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresetLogicTest {

    @Test
    fun parsesPresetsWithNumericOrTextIdsAndIgnoresUnknownFields() {
        val presets = parsePresetList(
            """
            [
              {"id": 7, "name": "Stealth", "eq": {"preamp": -4.6, "bands": [
                 {"type": "LSC", "fc": 105, "gain": 3.2, "q": 0.7, "enabled": true, "extra": 1}]},
               "source": "opra", "author": "oratory1990", "details": "on Harman", "kind": "iem",
               "favourite": true, "created": "2026-01-01T00:00:00", "updated": 12.5},
              {"id": "abc", "name": "Mine", "eq": {"preamp": 0, "bands": []}, "source": "mine"}
            ]
            """.trimIndent(),
        )
        assertEquals(2, presets.size)
        val first = presets[0]
        assertEquals(7L, first.idArg)
        assertEquals("7", first.key)
        assertEquals("Stealth", first.name)
        assertEquals(-4.6, first.eq.preamp, 1e-9)
        assertEquals("LSC", first.eq.bands[0].type)
        assertTrue(first.favourite)
        assertEquals("abc", presets[1].idArg)
        assertFalse(presets[1].favourite)
    }

    @Test
    fun keepsEachOnlineResultRawSoItCanBeOpenedAgain() {
        val results = parseOnlineResults(
            """[{"id": "x1", "name": "HIFIMAN Ananda", "source": "autoeq", "author": "oratory1990",
                 "kind": "headphone", "rig": {"name": "711"}}]""",
        )
        assertEquals(1, results.size)
        val result = results[0]
        assertEquals("HIFIMAN Ananda", result.name)
        assertEquals("autoeq", result.source)
        assertTrue(result.raw.contains("\"rig\""), "the raw JSON keeps fields the screen does not read")
    }

    @Test
    fun labelsSourcesAndChips() {
        assertEquals("Mine", sourceLabel("mine"))
        assertEquals("AutoEQ", sourceLabel("autoeq"))
        assertEquals("OPRA", sourceLabel("opra"))
        assertEquals("Other", sourceLabel(""))
        assertEquals(listOf("all", "autoeq", "opra"), SOURCE_CHIPS.map { it.first })
        assertEquals(listOf(null, "iem", "headphone"), KIND_CHIPS.map { it.first })
    }

    @Test
    fun idArgKeepsNumbersAsNumbers() {
        assertEquals(42L, idArgOf(JsonPrimitive(42)))
        assertEquals("a-b", idArgOf(JsonPrimitive("a-b")))
    }

    @Test
    fun keepsTheStrongestEnabledBandsInOriginalOrder() {
        // Bands 0..13 with |gain| = index, band 3 bypassed, plus a bypassed band with the largest gain.
        // Enabled bands rank first by |gain|: 13..4, then 2, 1, 0. Keeping 12 drops 0, 3 and the bypassed one.
        val bands = (0 until 14).map { i ->
            EqBandDto(type = "PK", fc = 100.0 + i, gain = i.toDouble(), q = 1.0, enabled = i != 3)
        } + EqBandDto(type = "PK", fc = 999.0, gain = -20.0, q = 1.0, enabled = false)
        val kept = bands.keepStrongest(12).map { it.fc }
        assertEquals(listOf(101.0, 102.0, 104.0, 105.0, 106.0, 107.0, 108.0, 109.0, 110.0, 111.0, 112.0, 113.0), kept)
    }

    @Test
    fun aListThatFitsIsUnchanged() {
        val bands = listOf(EqBandDto(gain = 1.0), EqBandDto(gain = -2.0))
        assertEquals(bands, bands.keepStrongest(12))
    }

    @Test
    fun fitsAndFilterCountReadTheBands() {
        val doc = EqDocument(
            preamp = -3.0,
            bands = (1..13).map { EqBandDto(enabled = it % 2 == 1) },
        )
        assertFalse(eqFits(doc))
        assertTrue(eqFits(EqDocument(bands = doc.bands.take(12))))
        assertEquals(7, enabledFilters(doc))
    }

    @Test
    fun presetCurveIsClampedToTheEditorLimits() {
        val state = presetEqState(
            EqDocument(preamp = 20.0, bands = listOf(EqBandDto(type = "XX", fc = 5.0, gain = 99.0, q = 0.0))),
        )
        assertEquals(12.0, state.preamp, 1e-9)
        assertEquals("PK", state.bands[0].type)
        assertEquals(20.0, state.bands[0].fc, 1e-9)
        assertEquals(30.0, state.bands[0].gain, 1e-9)
        assertEquals(0.1, state.bands[0].q, 1e-9)
    }
}
