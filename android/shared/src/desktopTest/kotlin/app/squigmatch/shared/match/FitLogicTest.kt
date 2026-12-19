package app.squigmatch.shared.match

import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Limits
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.Prefs
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FitLogicTest {
    private val engineJson = Json { ignoreUnknownKeys = true }

    @Test
    fun aProfileAndTheStartupDefaultsUseTheUsersValuesNotTheForcedOnes() {
        val set = engineJson.decodeFromString(app.squigmatch.shared.Settings.serializer(), """{
            "n_bands": 5, "band_cap": 5, "device": "Fake DAC", "locked": {"boost": "Fake DAC"},
            "limits": {"boost": 6.0}, "wish": {"n_bands": 10, "limits": {"boost": 20.0}}
        }""")
        val p = profileFrom(set, "  Mine ", 7L)
        assertEquals("Mine", p.name)
        assertEquals(10, p.bands)
        assertEquals(20.0, p.limits?.boost)
        // A default of 10 bands already matches the wish: nothing to send. A different one is sent.
        assertFalse(startupDefaultChanges(Defaults(bands = 10), set).containsKey("n_bands"))
        assertEquals(12, startupDefaultChanges(Defaults(bands = 12), set)["n_bands"]?.jsonPrimitive?.content?.toInt())
    }

    @Test
    fun aDeviceLocksTheSettingsItFixesAndTheWishKeepsTheUsersValues() {
        val set = engineJson.decodeFromString(app.squigmatch.shared.Settings.serializer(), """{
            "n_bands": 5, "band_cap": 5, "locked": {"boost": "Fake DAC", "q": "Fake DAC"},
            "limits": {"min": 20, "max": 16000, "boost": 6.0, "cut": -18.0, "q": 4.0, "rolloff": 8000, "cap": 6.0},
            "wish": {"n_bands": 10, "limits": {"min": 20, "max": 16000, "boost": 20.0, "cut": -18.0, "q": 10.0, "rolloff": 8000, "cap": 6.0}}
        }""")
        assertEquals("Fake DAC", lockedBy(set, LimitField.BOOST))
        assertEquals("Fake DAC", lockedBy(set, LimitField.Q))
        assertNull(lockedBy(set, LimitField.CUT))
        assertNull(lockedBy(set, LimitField.MIN))
        assertEquals("Set by Fake DAC", lockedHint("Fake DAC"))
        assertEquals(10, set.wish.nBands)
        assertEquals(20.0, set.wish.limits.boost)
        assertEquals(6.0, set.limits.boost)
        assertEquals(listOf(5, 8, 10, 15).map { bandChipEnabled(it, set.bandCap) }, listOf(true, false, false, false))
        assertEquals(5, bandBoxMax(100, set.bandCap))
        assertEquals(100, bandBoxMax(100, 100))
        assertEquals(1, bandBoxMax(100, 0))
    }

    @Test
    fun preferenceRangesAreTheWindowsOnes() {
        assertEquals(-3.0..3.0, FitRanges.TILT)
        assertEquals(-8.0..8.0, FitRanges.EAR_GAIN)
        assertEquals(-12.0..12.0, FitRanges.BASS)
        assertEquals(1, FitRanges.MIN_BANDS)
        assertEquals(100, FitRanges.MAX_BANDS)
    }

    @Test
    fun typedNumbersAreParsedAndClamped() {
        assertEquals(2.5, parseNumber(" 2,5 "))
        assertEquals(-3.0, parseNumber("-3 dB"))
        assertNull(parseNumber(""))
        assertNull(parseNumber("abc"))
        assertNull(parseNumber("-"))
        assertNull(parseNumber("1.2.3"))
        assertEquals(3.0, clampEntry("9", FitRanges.TILT))
        assertEquals(-3.0, clampEntry("-99", FitRanges.TILT))
        assertEquals(100.0, clampEntry("250", 1.0..100.0, integer = true))
        assertEquals(1.0, clampEntry("0", 1.0..100.0, integer = true))
        assertEquals(13.0, clampEntry("12.6", 1.0..100.0, integer = true))
        assertNull(clampEntry("x", FitRanges.TILT))
    }

    @Test
    fun entriesAreShownWithoutNeedlessDecimals() {
        assertEquals("10", formatEntry(10.0, 0))
        assertEquals("3", formatEntry(3.0, 1))
        assertEquals("2.5", formatEntry(2.5, 1))
        assertEquals("0.25", formatEntry(0.25, 2))
    }

    @Test
    fun limitRangesFollowTheDeviceAndFallBackToWideOnes() {
        assertEquals(1.0..12.0, limitRange(LimitField.BOOST, mapOf("boost" to listOf(1.0, 12.0))))
        assertEquals(-12.0..-1.0, limitRange(LimitField.CUT, mapOf("cut" to listOf(-12.0, -1.0))))
        assertEquals(20.0..1000.0, limitRange(LimitField.MIN, emptyMap()))
        assertEquals(2000.0..20000.0, limitRange(LimitField.MAX, mapOf("max" to listOf(5.0, 1.0))))   // reversed: ignored
    }

    @Test
    fun errorsAreGreenYellowOrOrange() {
        assertEquals(Quality.GOOD, errorQuality(0.99))
        assertEquals(Quality.FAIR, errorQuality(1.0))
        assertEquals(Quality.FAIR, errorQuality(1.99))
        assertEquals(Quality.POOR, errorQuality(2.0))
    }

    @Test
    fun wordingMatchesTheWindowsApp() {
        assertEquals("16k", hzLabel(16000.0))
        assertEquals("2.5k", hzLabel(2500.0))
        assertEquals("100", hzLabel(100.0))
        assertEquals("Error 20 Hz – 16k Hz", errorTileTitle(listOf(20.0, 16000.0)))
        assertEquals("Fit EQ", fitButtonLabel(30, 30))
        assertEquals("Fit EQ  ·  placebo strength", fitButtonLabel(31, 30))
    }

    @Test
    fun maxOutShowsWhatTheFitReallyUses() {
        val text = maxOutCaption(Limits(min = 20.0, max = 16000.0, boost = 12.0, cut = -12.0, q = 10.0))
        assertTrue("20 – 16k Hz" in text, text)
        assertTrue("boost up to 12 dB" in text, text)
        assertTrue("cut up to 12 dB" in text, text)
        assertTrue("Q up to 10" in text, text)
    }

    @Test
    fun slidersHaveOneStopPerStep() {
        assertEquals(59, sliderSteps(FitRanges.TILT, 0.1))      // 60 steps of 0.1 across -3..3
        assertEquals(47, sliderSteps(FitRanges.BASS, 0.5))
        assertEquals(31, sliderSteps(FitRanges.EAR_GAIN, 0.5))
    }

    private fun curve(id: Int, label: String, category: String, starred: Boolean = false) =
        CurveEntry(id = id, label = label, name = label, category = category, starred = starred)

    @Test
    fun theCurveListFiltersByEveryWordAndGroupsByStarThenCategory() {
        val list = listOf(
            curve(1, "Super 22 · Super* | 711", "reviewer", starred = true),
            curve(2, "Harman IE 2019v2 · Squig | 711", "standard"),
            curve(3, "Harman over-ear · Squig | hp", "standard"),
        )
        assertEquals(list, filterCurves(list, "  "))
        assertEquals(listOf(2, 3), filterCurves(list, "harman").map { it.id })
        assertEquals(listOf(2), filterCurves(list, "HARMAN ie").map { it.id })
        assertEquals(emptyList<CurveEntry>(), filterCurves(list, "bad guy"))
        assertEquals(listOf("Starred", "Standard targets", "Standard targets"), list.map(::curveHeading))
        assertEquals("Reviewer targets", curveHeading(curve(4, "x", "reviewer")))
    }

    @Test
    fun theSameCurveIsRecognisedByNameAndRig() {
        val a = CurveRef(name = "Harman IE 2019v2", rig = "711")
        assertTrue(sameCurve(a, CurveRef(name = "harman ie 2019v2", rig = "711", reviewer = "other")))
        assertFalse(sameCurve(a, CurveRef(name = "Harman IE 2019v2", rig = "5128")))
        assertFalse(sameCurve(a, null))
        assertFalse(sameCurve(null, null))
    }

    @Test
    fun aProfileIsListedLikeInTheWindowsApp() {
        val p = Profile(id = 1, name = "Daily", bands = 12, device = "Generic 10-band PEQ (±12 dB)", maxOut = true,
            targetCurve = CurveRef(name = "Harman IE"))
        assertEquals("12 bands · Generic 10-band PEQ (±12 dB) · Max out · ◎ Harman IE", profileSummary(p))
        assertEquals("10 bands", profileSummary(Profile(id = 2, name = "Plain")))
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun aProfileSavedByAnEarlierVersionStillLoads() {
        val old = """[{"id":5,"name":"Old","bands":8,"device":"X","maxOut":true,"shelves":false,"layer":true,
            "prefs":{"tilt":0.5,"bass":1.0,"treble":0.0,"eargain":2.0},"somethingElse":1}]"""
        val p = json.decodeFromString(ListSerializer(Profile.serializer()), old).single()
        assertEquals(8, p.bands)
        assertNull(p.limits)
        assertNull(p.smoothing)
        assertNull(p.targetCurve)
        val sent = profileSettings(p)
        // only what the old profile knew goes to the engine, so everything else keeps its value
        assertEquals(setOf("n_bands", "device", "max_out", "use_shelves", "layer_prefs", "prefs"), sent.keys)
        assertEquals(0.5, sent["prefs"]!!.jsonObject["tilt"]!!.jsonPrimitive.content.toDouble())
    }

    @Test
    fun aNewProfileSendsEverythingItStores() {
        val p = Profile(id = 1, name = "New", bands = 500, limits = Limits(min = 100.0, boost = 6.0), smoothing = false,
            agreement = true, normMode = "frequency", normHz = 800, rigComp = false, prefs = Prefs(tilt = -1.0))
        val sent = profileSettings(p)
        assertEquals("100", sent["n_bands"]!!.jsonPrimitive.content)       // clamped to 1..100
        assertEquals("false", sent["smoothing"]!!.jsonPrimitive.content)
        assertEquals("frequency", sent["norm_mode"]!!.jsonPrimitive.content)
        assertEquals("800", sent["norm_hz"]!!.jsonPrimitive.content)
        assertEquals("false", sent["rig_comp"]!!.jsonPrimitive.content)
        assertEquals(LimitField.entries.map { it.key }.toSet(), sent["limits"]!!.jsonObject.keys)
        assertEquals(100.0, sent["limits"]!!.jsonObject["min"]!!.jsonPrimitive.content.toDouble())
        // and the profile survives being stored and read back
        val again = json.decodeFromString(ListSerializer(Profile.serializer()), json.encodeToString(ListSerializer(Profile.serializer()), listOf(p)))
        assertEquals(p, again.single())
    }

    @Test
    fun aBlankDeviceIsNotSent() {
        assertFalse("device" in profileSettings(Profile(id = 1, name = "x", device = "")).keys)
    }
}
