package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.platform.inMemoryPlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The layer (shape and tone sliders): bands as Python builds them, limits, output, preamp, undo and saving. */
class EqLayerTest {
    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = "{}"
    })
    private val store = inMemoryPlatformServices().settings.open("eq_editor")

    private fun editor(initial: SharedEqState = eqBlankState()) = SharedEqEditorViewModel(
        engine, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, initial, store = store,
    )

    private fun band(gain: Double, fc: Double = 1000.0, on: Boolean = true) = SharedEqBand("PK", fc, gain, 1.0, on)
    private fun layer(shape: String = "flat", vararg tones: Pair<String, Double>) =
        tones.fold(EqLayer().withShape(shape)) { l, (id, v) -> l.withTone(id, v) }

    // ---- shared with Python

    private fun JsonElement?.number(unknown: Double) = this?.jsonPrimitive?.double ?: unknown

    private fun limitsFrom(o: JsonObject?): EqShapeDeviceLimits {
        if (o == null) return EqShapeDeviceLimits()
        return EqShapeDeviceLimits(
            shelves = o["shelves"]?.jsonPrimitive?.boolean ?: true,
            minFreq = o["min_freq"].number(EQ_FC_MIN), maxFreq = o["max_freq"].number(EQ_FC_MAX),
            maxBoostDb = o["max_boost_db"].number(EQ_GAIN_LIMIT), maxCutDb = o["max_cut_db"].number(-EQ_GAIN_LIMIT),
            minQ = o["min_q"].number(EQ_Q_MIN), maxQ = o["max_q"].number(EQ_Q_MAX),
        )
    }

    @Test fun bandsAndPreampAreTheGoldenOnesSharedWithPython() {
        val cases = Engine.json.parseToJsonElement(File("../../tests/data/eq_layer_golden.json").readText()) as JsonArray
        assertTrue(cases.size > 60)
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            var layer = EqLayer().withShape(c.getValue("shape").jsonPrimitive.content).withStrength(c.getValue("strength").number(100.0))
            c.getValue("tones").jsonObject.forEach { (id, v) -> layer = layer.withTone(id, v.number(0.0)) }
            val state = SharedEqState(layer = layer, limits = limitsFrom(c["device"] as? JsonObject), clipBase = 0.0).followingPeak()
            val expected = c.getValue("bands").jsonArray.map { it.jsonObject }.map {
                SharedEqBand(it.getValue("type").jsonPrimitive.content, it["fc"].number(0.0), it["gain"].number(0.0), it["q"].number(0.0))
            }
            assertEquals(expected, state.layerResult.bands, name)
            assertEquals(c.getValue("limited").jsonPrimitive.boolean, state.layerResult.limited, name)
            assertEquals(c.getValue("approximate").jsonPrimitive.boolean, state.layerResult.approximate, name)
            assertEquals(c["scale"].number(1.0), state.layerResult.scale, 1e-5, name)
            assertEquals(c["preamp"].number(9.0), state.preamp, 1e-9, name)
            if (state.outputBands.isNotEmpty()) for (fs in listOf(44_100.0, 48_000.0, 96_000.0)) {
                assertTrue(eqCurvePeakDb(state.outputBands, fs) + state.preamp <= 0.001, "$name at $fs")
            }
        }
    }

    @Test fun theBuiltInCopyOfTheDataIsTheWholeFile() {
        assertEquals(EqShapes.library(), EqShapes.defaultFallback())
    }

    // ---- the layer

    @Test fun aChosenShapeStartsAt100AndValuesStayInRange() {
        val v = EqLayer().withShape("v").withStrength(400.0)
        assertEquals(150.0, v.strength)
        assertEquals(100.0, v.withShape("w").strength)
        assertEquals(EqLayer(), v.withShape("nope"))
        assertEquals(8.0, layer("flat", "bass" to 20.0).tone("bass"))
        assertEquals(EqLayer(), layer("flat", "low_volume" to -3.0, "bass" to Double.NaN, "nope" to 2.0))
        assertTrue(eqLayerBands(EqLayer().withShape("v").withStrength(0.0)).bands.isEmpty())
    }

    @Test fun theCapScalesEveryGainTogetherAndSaysSo() {
        val free = eqLayerBands(layer("bass_lift"))
        assertFalse(free.limited)
        val big = eqLayerBands(layer("big_v", "bass" to 8.0, "treble" to 6.0).withStrength(150.0))
        assertTrue(big.limited)
        assertTrue(big.scale < 1.0)
        assertTrue(eqCurvePeakDb(big.bands) <= 12.001)
        assertEquals(-4.0 * 1.5 * big.scale, big.bands.first { it.fc == 1000.0 }.gain, 0.006)
    }

    @Test fun aDeviceWithoutShelvesGetsPeaksAndIsReportedApproximate() {
        val r = eqLayerBands(layer("bass_lift"), EqShapeDeviceLimits(shelves = false))
        assertTrue(r.approximate)
        assertEquals("PK", r.bands.single().type)
        assertFalse(eqLayerBands(layer("bass_lift")).approximate)
    }

    // ---- what leaves

    @Test fun theOutputIsOwnBandsThenTheLayerWithoutFlatOrSwitchedOffOnes() {
        val s = SharedEqState(listOf(band(0.0), band(2.0, 200.0), band(3.0, 300.0, on = false)), layer = layer("bass_lift"))
        assertEquals(listOf(200.0, 105.0), s.outputBands.map { it.fc })
        val flat = SharedEqState(eqSpreadBands(5))
        assertEquals(flat.bands, flat.outputBands, "an all-flat EQ stays as it is")
        assertEquals(listOf(105.0), flat.copy(layer = layer("bass_lift")).outputBands.map { it.fc })
        assertEquals(flat.bands.size, flat.toOutputDocument().bands.size)
    }

    @Test fun aFivedbBoostGetsExactlyMinus5() {
        val s = SharedEqState(listOf(SharedEqBand("LSC", 105.0, 5.0, 0.7)))
        assertEquals(-5.0, s.avoidClipping().preamp)
        assertEquals(-5.0, SharedEqState(layer = layer("bass_lift"), clipBase = 0.0).followingPeak().preamp)
    }

    @Test fun thePreampFollowsTheCombinedPeakButNeverAboveTheUsersOwn() {
        val session = SharedEqSession(SharedEqState(listOf(band(3.0)), preamp = -8.0))
        session.setAutoClip(true)
        session.setShape("bass_lift")
        assertEquals(-8.0, session.state.preamp)
        session.setStrength(150.0)
        session.setTone("bass", 8.0)
        assertTrue(session.state.preamp < -8.0)
        assertTrue(session.state.peakDb() <= 0.001)
        session.setShape("flat")
        session.setTone("bass", 0.0)
        assertEquals(-8.0, session.state.preamp)
    }

    // ---- the band limit

    @Test fun aShapeOrSliderThatWouldGoOverIsRefusedAndALaterOverflowIsCounted() {
        val five = EqShapeDeviceLimits(maxBands = 5)
        val session = SharedEqSession(SharedEqState(List(3) { band(1.0, 100.0 * (it + 1)) }))
        session.setLimits(five)
        assertFalse(session.state.shapeFits("w"))
        assertTrue(session.state.shapeFits("warm"))
        assertFalse(session.setShape("w"))
        assertTrue(session.setShape("warm"))
        assertFalse(session.state.toneFits("bass"))
        assertFalse(session.setTone("bass", 2.0))
        assertEquals(0, session.state.bandsOver)
        session.setLimits(EqShapeDeviceLimits(maxBands = 4))
        assertEquals(1, session.state.bandsOver)
        assertEquals(5, session.state.outputBands.size, "nothing is dropped")
        assertTrue(session.setShape("bass_lift"), "a change that needs fewer bands is always allowed")
        assertEquals(0, session.state.bandsOver)
    }

    // Strength is not refused like a shape or slider: what it brings back is only counted.
    @Test fun raisingStrengthFromZeroCanGoOverWithoutAWordAndIsCounted() {
        val vm = editor(SharedEqState())
        vm.setDeviceLimits(EqShapeDeviceLimits(maxBands = 3))
        vm.chooseShape("v")
        vm.setStrength(0.0)
        vm.addAt(200.0, 2.0)
        vm.addAt(2000.0, -2.0)
        vm.consumeMessage()
        vm.setStrength(100.0)
        assertEquals(null, vm.ui.value.message)
        assertEquals(100.0, vm.ui.value.eq.layer.strength)
        assertEquals(2, vm.ui.value.eq.bandsOver)
    }

    @Test fun flatOwnBandsDoNotUseUpTheLimit() {
        val s = eqBlankState().copy(limits = EqShapeDeviceLimits(maxBands = 5))
        assertTrue(s.shapeFits("w"))
        assertTrue(s.toneFits("tilt"))
    }

    @Test fun turningIntoBandsIsOneUndoStepAndSoundsTheSame() {
        val session = SharedEqSession(SharedEqState(listOf(band(2.0))))
        assertFalse(session.turnIntoBands())
        session.setShape("v")
        val before = session.state.outputBands
        assertTrue(session.turnIntoBands())
        assertEquals(before, session.state.bands)
        assertTrue(session.state.layer.isEmpty)
        session.undo()
        assertEquals("v", session.state.layer.shape)
        assertEquals(1, session.state.bands.size)
        val full = SharedEqSession(SharedEqState(eqSpreadBands(12), layer = layer("v")))
        assertFalse(full.turnIntoBands())
        assertEquals("v", full.state.layer.shape)
    }

    // ---- undo, Restore, Start from

    @Test fun undoRedoAndRestoreIncludeTheLayerAndAShapeNeverMovesTheRestorePoint() {
        val session = SharedEqSession()
        session.load(SharedEqState(listOf(band(2.0))))
        session.setShape("warm")
        session.beginEdit()
        for (pct in listOf(110.0, 120.0, 130.0)) session.setStrength(pct)
        session.endEdit()
        session.undo()
        assertEquals(100.0, session.state.layer.strength)
        session.undo()
        assertTrue(session.state.layer.isEmpty)
        session.redo()
        session.redo()
        assertEquals(130.0, session.state.layer.strength)
        assertTrue(session.canRestore)
        assertTrue(session.edited)
        session.restore()
        assertTrue(session.state.layer.isEmpty)
        assertFalse(session.canRestore)
        session.undo()
        assertEquals("warm", session.state.layer.shape)
    }

    @Test fun undoBuildsTheLayerForTheDeviceChosenNow() {
        val session = SharedEqSession()
        session.setShape("bass_lift")
        session.setShape("v")
        session.setLimits(EqShapeDeviceLimits(shelves = false))
        session.undo()
        assertTrue(session.state.layerResult.approximate)
    }

    @Test fun everyStartFromReplacesTheBandsClearsTheLayerAndIsOneUndoStep() {
        val vm = editor()
        val starts = listOf<() -> Unit>(
            { vm.startBlank() },
            { vm.loadDocument(EqDocument(-3.0, listOf(EqBandDto("PK", 500.0, 3.0, 1.0, true))), "Saved") },
        )
        for (start in starts) {
            vm.edit(0) { it.copy(gain = 1.5) }
            vm.chooseShape("v")
            val before = vm.ui.value.eq
            start()
            assertTrue(vm.ui.value.eq.layer.isEmpty)
            assertFalse(vm.ui.value.canRestore)
            val after = vm.ui.value.eq
            vm.undo()
            assertEquals(before.bands, vm.ui.value.eq.bands)
            assertEquals(before.layer, vm.ui.value.eq.layer)
            vm.redo()
            assertEquals(after.bands, vm.ui.value.eq.bands)
        }
    }

    @Test fun aNewEqAndBlankHaveAvoidClippingOn() {
        val vm = editor()
        assertTrue(vm.ui.value.autoClip)
        assertEquals(5, vm.ui.value.eq.bands.size)
        vm.setAutoClip(false)
        vm.startBlank()
        assertTrue(vm.ui.value.autoClip)
    }

    @Test fun theViewModelSaysWhenThereAreNoFreeBands() {
        val vm = editor()
        vm.setDeviceLimits(EqShapeDeviceLimits(maxBands = 1))
        vm.chooseShape("w")
        assertEquals("No free bands: remove one", vm.ui.value.message)
        assertTrue(vm.ui.value.eq.layer.isEmpty)
    }

    // ---- saving

    @Test fun theLayerIsSavedAndAnOlderReaderStillGetsTheOwnBands() {
        val vm = editor()
        vm.edit(0) { it.copy(gain = 2.0) }
        vm.chooseShape("warm")
        vm.setStrength(80.0)
        vm.setTone("bass", 3.0)
        val again = editor().ui.value.eq
        assertEquals(vm.ui.value.eq.layer, again.layer)
        assertEquals(vm.ui.value.eq.bands, again.bands)
        assertEquals(vm.ui.value.eq.preamp, again.preamp)
        // what an older version reads: the same keys as before, holding the own bands only
        val saved = Engine.json.parseToJsonElement(store.getString("state")!!).jsonObject
        assertNotNull(saved["layer"])
        assertEquals(5, saved.getValue("eq").jsonObject.getValue("bands").jsonArray.size)
    }

    @Test fun anOldSaveLoadsWithNoLayerAndDamagedLayerValuesFallBack() {
        fun load(layer: String): SharedEqState {
            store.putString("state", """{"title":"T","eq":{"preamp":-2.0,"bands":[{"type":"PK","fc":100.0,"gain":2.0,"q":1.0,"enabled":true}]}$layer}""")
            val eq = editor().ui.value.eq
            assertEquals(1, eq.bands.size, "the bands are never lost: $layer")
            return eq
        }
        assertTrue(load("").layer.isEmpty)
        for (bad in listOf("5", "\"x\"", "[1]", "null", "{}", """{"shape":"gone","strength":50}""", """{"shape":7,"tones":[1]}""")) {
            assertTrue(load(""","layer":$bad""").layer.isEmpty, bad)
        }
        val odd = load(""","layer":{"shape":"v","strength":NaN,"tones":{"bass":99,"treble":"loud","warmth":NaN,"gone":1}}""").layer
        assertEquals(EqLayer("v", 100.0, mapOf("bass" to 8.0)), odd)
        assertEquals(0.0, load(""","layer":{"shape":"v","strength":-5}""").layer.strength)
    }
}
