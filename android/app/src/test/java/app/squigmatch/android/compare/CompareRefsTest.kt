package app.squigmatch.android.compare

import app.squigmatch.shared.compare.REFERENCE_CAP
import app.squigmatch.shared.compare.parseCmpRender
import app.squigmatch.shared.compare.parseCmpState

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// References, tilt and the rig converter: the payloads are the examples in android/ENGINE_API.md ("References, tilt").
private const val REF_STATE_JSON = """{
  "curves": [{"id": "a1", "kind": "measurement", "label": "Performer 8s — Rev", "colour": "#E4572E", "rig": "711"}],
  "references": [
    {"id": "r1", "kind": "target", "label": "JM-1 DF target — Rev", "colour": "#8A8F98", "rig": "5128", "name": "JM-1 DF",
     "reviewer": "Rev", "loaded": true},
    {"id": "r2", "kind": "target", "label": "Super 22", "colour": "#B08968", "name": "Super 22", "hidden": true, "loaded": false}
  ],
  "ref_cap": 4, "ref_palette": ["#8A8F98", "#B08968", "#7F9C96", "#A78BA5"],
  "tilt": {"tilt_db_oct": -0.8, "bass_db": 6.0, "treble_db": 0.0, "ear_db": 1.5},
  "tilt_ranges": {"tilt_db_oct": [-4, 4], "bass_db": [-15, 15], "treble_db": [-15, 15], "ear_db": [-10, 10]},
  "converter": {"installed": true, "source": "median of 40 pairs", "points": 143, "acknowledged": true, "ack_text": "A 711 → 5128 …"},
  "norm": {"mode": "band", "hz": 500, "phon": 60}, "baseline_id": "r1", "smoothing_oct": 0.0, "channel": "avg", "count": 1, "cap": 10
}"""

private const val REF_RENDER_JSON = """{
  "freqs": [20.0, 1000.0, 20000.0],
  "series": [
    {"id": "a1", "label": "Performer 8s — Rev", "colour": "#E4572E", "dashed": false, "kind": "measurement", "db": [0.0, 0.0, 0.0],
     "rig": "711", "reference": false, "tilt": "", "converted": "", "note": ""},
    {"id": "r1", "label": "JM-1 DF (tilt −0.8, bass +6)", "colour": "#8A8F98", "dashed": true, "kind": "target", "db": [4.0, 0.0, -4.0],
     "rig": "5128", "reference": true, "tilt": "tilt −0.8, bass +6", "converted": "5128→711", "note": ""},
    {"id": "r2", "label": "Super 22", "colour": "#B08968", "dashed": true, "kind": "target", "db": [1.0, 0.0, -1.0], "rig": "5128",
     "reference": true, "tilt": "", "converted": "", "note": "Super 22 is a 5128 target; shown as-is on 711 measurements."}
  ],
  "y_range": [-15.0, 15.0], "y_center": 0.0, "baseline_id": "r1", "rig_warning": "", "rig_target": "711",
  "notes": ["Super 22 is a 5128 target; shown as-is on 711 measurements."], "missing": [], "truncated": 0
}"""

class CompareRefsTest {
    @Test
    fun parsesReferencesTiltAndConverter() {
        val s = parseCmpState(REF_STATE_JSON)
        assertEquals(1, s.curves.size)
        assertEquals(listOf("r1", "r2"), s.references.map { it.id })
        assertTrue(s.references[1].hidden)
        assertFalse(s.references[1].loaded)
        assertEquals(4, s.refCap)
        assertEquals(-0.8, s.tilt.tiltDbOct)
        assertEquals(6.0, s.tilt.bassDb)
        assertEquals(1.5, s.tilt.earDb)
        assertTrue(s.tilt.active)
        assertEquals(listOf(-15.0, 15.0), s.tiltRanges["bass_db"])
        assertEquals(4, s.refPalette.size)
        assertTrue(s.converter.installed)
        assertEquals(143, s.converter.points)
        assertEquals("r1", s.baselineId)
        assertEquals("r1", s.curve("r1")?.id)                   // a reference can be the baseline, and is found by curve()
    }

    @Test
    fun oldPayloadsWithoutTheNewFieldsStillParse() {
        val s = parseCmpState("""{"curves": [], "count": 0}""")
        assertTrue(s.references.isEmpty())
        assertFalse(s.tilt.active)
        assertFalse(s.converter.installed)
        assertEquals(REFERENCE_CAP, s.refCap)
        val r = parseCmpRender("""{"freqs": [], "series": [{"id": "x"}]}""")
        assertFalse(r.series[0].reference)
        assertEquals("", r.series[0].converted)
        assertTrue(r.notes.isEmpty())
    }

    @Test
    fun parsesRenderedReferences() {
        val r = parseCmpRender(REF_RENDER_JSON)
        val ref = r.series.first { it.id == "r1" }
        assertTrue(ref.reference && ref.dashed)
        assertEquals("tilt −0.8, bass +6", ref.tilt)
        assertEquals("converted 5128→711", convertedBadge(ref))
        assertNull(convertedBadge(r.series[0]))
        assertEquals(1, r.notes.size)
        assertTrue(r.series[2].note.contains("5128 target"))
        assertTrue(legendItems(r)[1].name.startsWith("JM-1 DF (tilt −0.8"))   // chips are shortened
    }

    @Test
    fun patchesAreTheEnginesJson() {
        assertEquals("""{"tilt":{"tilt_db_oct":-0.80}}""", tiltPatch("tilt_db_oct", -0.8))
        assertEquals("""{"tilt":{"reset":true}}""", tiltResetPatch())
        assertEquals("""{"references":{"r1":{"hidden":true}}}""", refHiddenPatch("r1", true))
        assertEquals("""{"references":{"r1":{"colour":"#112233"}}}""", refColourPatch("r1", "#112233"))
    }

    @Test
    fun tiltValuesSnapAndRead() {
        assertEquals(-0.8, snapTilt(-0.83, 0.1, listOf(-4.0, 4.0)), 1e-9)
        assertEquals(4.0, snapTilt(9.0, 0.1, listOf(-4.0, 4.0)), 1e-9)
        assertEquals(6.5, snapTilt(6.4, 0.5, listOf(-15.0, 15.0)), 1e-9)
        assertEquals("−0.8 dB/oct", tiltValueText(-0.8, "dB/oct"))
        assertEquals("+6 dB", tiltValueText(6.0, "dB"))
        assertEquals("0 dB", tiltValueText(0.0, "dB"))
        assertEquals(listOf("tilt_db_oct", "bass_db", "treble_db", "ear_db"), TILT_FIELDS.map { it.key })
        assertEquals(1.5, parseCmpState(REF_STATE_JSON).tilt.value("ear_db"))
    }

    @Test
    fun referencesHaveTheirOwnCap() {
        val s = parseCmpState(REF_STATE_JSON)
        assertFalse(referencesFull(s))
        assertFalse(referencesFull(s, pending = 1))
        assertTrue(referencesFull(s, pending = 2))
        // the curve cap (10) is a different number: 1 curve + 2 references are nowhere near it
        assertFalse(atCap(s.count))
        assertEquals("Up to 4 references", referenceCapMessage())
    }

    @Test
    fun referenceRowSaysWhoWhichRigAndTheBadge() {
        val s = parseCmpState(REF_STATE_JSON)
        val r = parseCmpRender(REF_RENDER_JSON)
        assertEquals("Rev · 5128 rig · converted 5128→711", referenceSubtitle(s.references[0], r.series[1]))
        assertEquals("", referenceSubtitle(s.references[1], r.series[2]))
    }

    @Test
    fun theAcknowledgementIsInPlainWords() {
        assertTrue(CONVERTER_ACK_FALLBACK.contains("average difference between two rigs"))
        assertTrue(CONVERTER_ACK_FALLBACK.contains("several dB off"))
        assertTrue(CONVERTER_ACK_FALLBACK.contains("not as a measurement"))
        assertEquals("I understand, use it", CONVERTER_ACK_BUTTON)
        assertTrue(needsAcknowledgement("Read the note about rig conversion and confirm before the converter is used."))
        assertFalse(needsAcknowledgement("\"freqs\" must be positive and strictly increasing."))
    }
}
