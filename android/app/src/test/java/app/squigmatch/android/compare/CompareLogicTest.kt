package app.squigmatch.android.compare

import app.squigmatch.shared.compare.CmpNorm
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.parseCmpImport
import app.squigmatch.shared.compare.parseCmpRender
import app.squigmatch.shared.compare.parseCmpSets
import app.squigmatch.shared.compare.parseCmpShare
import app.squigmatch.shared.compare.parseCmpState

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// The payloads are the examples of android/ENGINE_API.md ("Compare"), trimmed to a few frequencies.
private const val GET_JSON = """{
  "curves": [
    {"id": "a1b2c3d4", "kind": "measurement", "label": "Kiwi Ears Performer 8s — Rev", "colour": "#E4572E",
     "offset_db": 1.5, "hidden": false, "pinned": true, "rig": "711", "base_url": "https://x.squig.link/", "model": "Performer 8s",
     "variant": "", "file": "Performer 8s", "name": "", "reviewer": "Rev", "url": "", "loaded": true, "channels": 2,
     "channels_available": true},
    {"id": "t0000001", "kind": "target", "label": "Harman IE 2019", "colour": "#17BEBB", "offset_db": 0.0,
     "hidden": true, "pinned": false, "rig": "711", "name": "Harman IE 2019", "loaded": true, "channels": 0,
     "channels_available": false, "future_field": 1}
  ],
  "norm": {"mode": "phon", "hz": 500, "phon": 60}, "baseline_id": "a1b2c3d4", "smoothing_oct": 0.0833333,
  "channel": "avg", "count": 2, "cap": 10, "channels_available": true,
  "smoothings": [0, 0.0416667, 0.0833333, 0.1666667, 0.3333333], "palette": ["#E4572E", "#17BEBB"],
  "norm_hz_range": [20, 20000], "norm_phon_range": [10, 100], "offset_range": 20
}"""

private const val RENDER_JSON = """{
  "freqs": [20.0, 1000.0, 20000.0],
  "series": [
    {"id": "a1b2c3d4", "label": "Kiwi Ears Performer 8s — Rev", "colour": "#E4572E", "dashed": false, "kind": "measurement",
     "db": [0.12, 0.0, null], "hidden": false, "pinned": false, "rig": "711", "offset_db": 0.0, "channels_available": true,
     "imbalance": {"flag": true, "worst_db": 3.0, "lo_hz": 301.0, "hi_hz": 2990.0, "score": 9.6}},
    {"id": "t0000001", "label": "Harman IE 2019", "colour": "#17BEBB", "dashed": true, "kind": "target",
     "db": [1.0, 2.0, 3.0], "hidden": true, "pinned": false, "rig": "711", "offset_db": 0.0, "channels_available": false,
     "imbalance": null}
  ],
  "y_range": [-15.0, 15.0], "y_center": 0.0, "baseline_id": null, "rig_warning": "Curves from different rigs (711 and 5128)",
  "rig_target": "711", "missing": [], "truncated": 0
}"""

class CompareLogicTest {
    // ---- parsing

    @Test
    fun cmpGetParsesTheCurvesAndSettings() {
        val s = parseCmpState(GET_JSON)
        assertEquals(2, s.count)
        assertEquals(10, s.cap)
        val first = s.curves[0]
        assertEquals("Kiwi Ears Performer 8s — Rev", first.label)
        assertEquals(1.5, first.offsetDb, 0.0)
        assertTrue(first.pinned)
        assertTrue(first.channelsAvailable)
        assertEquals(2, first.channels)
        assertTrue(s.curves[1].isTarget)
        assertTrue(s.curves[1].hidden)
        assertEquals("phon", s.norm.mode)
        assertEquals(60.0, s.norm.phon, 0.0)
        assertEquals("a1b2c3d4", s.baselineId)
        assertEquals(listOf(0.0, 0.0416667, 0.0833333, 0.1666667, 0.3333333), s.smoothings)
        assertEquals(20.0, s.offsetRange, 0.0)
        assertTrue(s.channelsAvailable)
        assertEquals("Harman IE 2019", s.curve("t0000001")?.title())
        assertNull(s.curve(null))
    }

    @Test
    fun cmpRenderParsesNullsAndTheImbalanceFlag() {
        val r = parseCmpRender(RENDER_JSON)
        assertEquals(3, r.freqs.size)
        assertEquals(listOf(0.12f, 0f, null), r.series[0].db)
        assertTrue(r.series[0].imbalance!!.flag)
        assertEquals(3.0, r.series[0].imbalance!!.worstDb, 0.0)
        assertNull(r.series[1].imbalance)
        assertTrue(r.series[1].dashed)
        assertEquals(listOf(-15f, 15f), r.yRange)
        assertTrue(r.rigWarning.startsWith("Curves from different rigs"))
        assertEquals(0, r.truncated)
    }

    @Test
    fun shareImportAndSetsParse() {
        val share = parseCmpShare("""{"code": "sm1:abc", "squig_link": null}""")
        assertEquals("sm1:abc", share.code)
        assertNull(share.squigLink)
        assertEquals("https://x.squig.link/?share=A_1", parseCmpShare("""{"code":"sm1:x","squig_link":"https://x.squig.link/?share=A_1"}""").squigLink)
        val imp = parseCmpImport("""{"notes": ["one missing"], "state": $GET_JSON}""")
        assertEquals(listOf("one missing"), imp.notes)
        assertEquals(2, imp.state.curves.size)
        val sets = parseCmpSets("""[{"id": "s1", "name": "Mine", "created": 1766500000.25, "updated": 1766500001.5, "curves": 3}]""")
        assertEquals("Mine", sets.single().name)
        assertEquals(3, sets.single().curves)
    }

    // ---- cap

    @Test
    fun theCapRefusalGetsThePhoneWording() {
        assertEquals("Up to 10 curves on the phone", capMessage())
        val engine = "Compare holds up to 10 curves: remove one first."
        assertTrue(isCapRefusal(engine))
        assertEquals("Up to 10 curves on the phone", addErrorText(engine))
        assertEquals("No IEM with id 5", addErrorText("No IEM with id 5"))
        assertEquals("That curve could not be added.", addErrorText(null))
        assertFalse(isCapRefusal("Something else"))
        assertTrue(atCap(10))
        assertFalse(atCap(9))
    }

    // ---- legend and visibility

    @Test
    fun theLegendHasOneChipPerSeriesAndHiddenOnesAreNotVisible() {
        val r = parseCmpRender(RENDER_JSON)
        val items = legendItems(r)
        assertEquals(listOf("Kiwi Ears Performer 8s", "Harman IE 2019"), items.map { it.name })
        assertEquals(listOf(true, false), items.map { it.visible })
        assertEquals(listOf(false, true), items.map { it.dashed })
        assertEquals(listOf("a1b2c3d4"), visibleSeries(r).map { it.id })
        assertTrue(legendItems(null).isEmpty())
    }

    @Test
    fun tappingAChipPatchesTheHiddenFlag() {
        val items = legendItems(parseCmpRender(RENDER_JSON))
        // the screen sends "hidden = currently visible"
        assertEquals("""{"curves":{"a1b2c3d4":{"hidden":true}}}""", hiddenPatch(items[0].id, items[0].visible))
        assertEquals("""{"curves":{"t0000001":{"hidden":false}}}""", hiddenPatch(items[1].id, items[1].visible))
    }

    @Test
    fun patchesAreValidJsonForTheBridge() {
        assertEquals("""{"baseline_id":null}""", baselinePatch(null))
        assertEquals("""{"baseline_id":"abc"}""", baselinePatch("abc"))
        assertEquals("""{"channel":"L"}""", channelPatch("L"))
        assertEquals("""{"norm":{"mode":"band"}}""", normPatch("band"))
        assertEquals("""{"norm":{"mode":"hz","hz":1000.0}}""", normPatch("hz", 1000.0))
        assertEquals("""{"norm":{"mode":"phon","phon":70.0}}""", normPatch("phon", 70.0))
        assertEquals("""{"curves":{"x":{"offset_db":-2.5}}}""", offsetPatch("x", -2.5))
        assertEquals("""{"curves":{"x":{"colour":"#112233"}}}""", colourPatch("x", "#112233"))
        assertEquals("""{"curves":{"x":{"pinned":true}}}""", pinnedPatch("x", true))
        assertTrue(smoothingPatch(1.0 / 6).startsWith("""{"smoothing_oct":0.1666"""))
    }

    // ---- labels

    @Test
    fun chipLabelsReadPlainly() {
        assertEquals("Loudness", normLabel(CmpNorm("band")))
        assertEquals("At 500 Hz", normLabel(CmpNorm("hz", hz = 500.0)))
        assertEquals("At 1.5 kHz", normLabel(CmpNorm("hz", hz = 1500.0)))
        assertEquals("60 phon", normLabel(CmpNorm("phon", phon = 60.0)))
        assertEquals("Off", smoothingLabel(0.0))
        assertEquals("1/24 oct", smoothingLabel(1.0 / 24))
        assertEquals("1/3 oct", smoothingLabel(0.3333333))
        assertEquals("Left", channelLabel("L"))
        assertEquals("Average", channelLabel("avg"))
    }

    @Test
    fun leftAndRightNeedACurveWithBothChannels() {
        val none = CmpState(channelsAvailable = false)
        val some = CmpState(channelsAvailable = true)
        assertTrue(channelEnabled("avg", none))
        assertFalse(channelEnabled("L", none))
        assertFalse(channelEnabled("R", none))
        assertTrue(channelEnabled("L", some))
    }

    @Test
    fun theBaselineChipNamesTheCurveOrSaysNone() {
        val s = parseCmpState(GET_JSON)
        assertEquals("Kiwi Ears Perfo…", baselineLabel(s))
        assertEquals("None", baselineLabel(s.copy(baselineId = null)))
    }

    @Test
    fun theRowSubtitleLeavesOutWhatIsBlank() {
        val s = parseCmpState(GET_JSON)
        assertEquals("Rev · 711 · +1.5 dB", curveSubtitle(s.curves[0]))
        assertEquals("Target · 711", curveSubtitle(s.curves[1]))
    }

    @Test
    fun theOffsetSnapsToHalfDecibelsInsideTheRange() {
        assertEquals(1.5, snapOffset(1.62), 0.0)
        assertEquals(-20.0, snapOffset(-31.0), 0.0)
        assertEquals(20.0, snapOffset(25.0), 0.0)
        assertEquals(0.0, snapOffset(0.2), 0.0)
        assertEquals("+1.5 dB", offsetText(1.5))
    }

    @Test
    fun theImbalanceNoteOnlyAppearsForAFlaggedCurve() {
        val r = parseCmpRender(RENDER_JSON)
        val text = imbalanceText(r.series[0])
        assertNotNull(text)
        assertTrue(text!!.contains("3.0 dB"))
        assertTrue(text.contains("301 Hz") && text.contains("2.99 kHz"))
        assertNull(imbalanceText(r.series[1]))
        assertNull(imbalanceText(null))
    }

    // ---- readout

    @Test
    fun theReadoutListsVisibleSeriesAndSkipsGaps() {
        val r = parseCmpRender(RENDER_JSON)
        val rows = readoutRows(r, 0)
        assertEquals(listOf("a1b2c3d4"), rows.map { it.id })   // the target is hidden
        assertEquals(0.12f, rows[0].db)
        assertTrue(readoutRows(r, 2).isEmpty())                // null at 20 kHz
        assertTrue(readoutRows(r, 99).isEmpty())
    }

    @Test
    fun theReadoutHeadingNamesTheBaseline() {
        val r = parseCmpRender(RENDER_JSON)
        val s = parseCmpState(GET_JSON)
        assertEquals("1.00 kHz", readoutHeading(1000f, r, s))
        assertEquals("250 Hz vs Kiwi Ears Perform…", readoutHeading(250f, r.copy(baselineId = "a1b2c3d4"), s))
    }

    // ---- colours on light and dark

    @Test
    fun hexColoursParse() {
        assertEquals(0xFFE4572E.toInt(), parseHexColour("#E4572E"))
        assertNull(parseHexColour("E4572"))
        assertNull(parseHexColour("#GGGGGG"))
        assertEquals("#E4572E", toHex(0xFFE4572E.toInt()))
    }

    @Test
    fun aColourThatContrastsIsKeptAndOneThatDoesNotIsMoved() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val orange = 0xFFE4572E.toInt()
        assertEquals(orange, colourForSurface(orange, black))
        val pale = 0xFFFFF3B0.toInt()
        val onWhite = colourForSurface(pale, white)
        assertTrue(contrastRatio(onWhite, white) >= 3.0)
        val darkBlue = 0xFF101040.toInt()
        val onBlack = colourForSurface(darkBlue, black)
        assertTrue(contrastRatio(onBlack, black) >= 3.0)
    }

    @Test
    fun everyPaletteColourIsSeenOnLightAndDarkSurfaces() {
        val palette = parseCmpState(GET_JSON).palette + listOf("#000000", "#FFFFFF", "#FFFF00", "#00FFFF")
        for (hex in palette) {
            val c = parseHexColour(hex)!!
            assertTrue(contrastRatio(colourForSurface(c, 0xFFFFFFFF.toInt()), 0xFFFFFFFF.toInt()) >= 3.0, hex)
            assertTrue(contrastRatio(colourForSurface(c, 0xFF101010.toInt()), 0xFF101010.toInt()) >= 3.0, hex)
        }
    }
}
