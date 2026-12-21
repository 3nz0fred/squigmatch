package app.squigmatch.shared.match

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.Settings
import app.squigmatch.shared.platform.InMemorySettingsStore
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.settings.Profile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The whole-phase review's fix wave: target search with a curve loaded, stale notices and errors, a retry for the index, the nouns. */
class MatchViewModelFinalFixTest {
    private val rigs = mutableListOf<Rig>()
    @AfterEach fun close() { rigs.forEach { it.close() } }

    /** An engine whose search finds two models. */
    private class SearchBridge : FakeBridge() {
        override fun call(fn: String, args: List<Any?>): String {
            if (fn == "search") {
                calls += fn to args
                return json.encodeToString(ListSerializer(SearchHit.serializer()), listOf(SearchHit(5, "Moondrop Blessing 2"), SearchHit(6, "Moondrop Aria")))
            }
            return super.call(fn, args)
        }
    }

    private fun rig(bridge: FakeBridge = SearchBridge(), kind: String = "iem", configure: Rig.() -> Unit = {}) =
        Rig(bridge = bridge, kind = kind).also { configure(it); rigs += it }.started()

    private val harman = CurveRef("Harman IE 2019", rig = "711")

    // ---- 1. target search with a curve loaded

    @Test fun targetSearchWorksWhileACurveIsTheTarget() {
        val r = rig { bridge.state = EngineState(settings = Settings(targetCurve = harman)) }
        assertTrue(r.vm.state!!.settings.targetCurve != null)
        r.vm.onQuery(Side.Target, "ab")
        // the search waits 150 ms (a debounce) on the UI scope; Unconfined runs the delay on a timer thread
        waitFor { r.vm.hits(Side.Target).isNotEmpty() }
        assertEquals(listOf(5, 6), r.vm.hits(Side.Target).map { it.id })
        assertEquals(1, r.bridge.callsOf("search").size)
    }

    @Test fun pickingAHitReplacesTheCurveTargetWithTheIem() {
        val r = rig { bridge.state = EngineState(settings = Settings(targetCurve = harman)) }
        r.vm.onQuery(Side.Target, "ab")
        waitFor { r.vm.hits(Side.Target).isNotEmpty() }
        r.vm.pick(Side.Target, r.vm.hits(Side.Target).first())
        val load = r.bridge.callsOf("load").single().second
        assertEquals(listOf("iem", "target", 5), load.take(3))
        assertTrue(r.vm.hits(Side.Target).isEmpty(), "the list closes after a pick")
    }

    @Test fun aProfileWithACurveDoesNotBlockTheSearch() {
        val r = rig()
        r.vm.loadProfile(Profile(id = 1, name = "P", bands = 8, targetCurve = harman))
        r.bridge.state = EngineState(settings = Settings(targetCurve = harman)); r.vm.refreshState()
        r.vm.onQuery(Side.Target, "ab")
        waitFor { r.vm.hits(Side.Target).isNotEmpty() }
        r.vm.clearHits(Side.Target)
        assertTrue(r.vm.hits(Side.Target).isEmpty())
        r.vm.onQuery(Side.Source, "ab")
        waitFor { r.vm.hits(Side.Source).isNotEmpty() }
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 20000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(what(), "timed out")
    }

    // ---- 2. stale notice and error

    @Test fun theRestartNoticeGoesAwayAfterASuccessfulFit() {
        val r = rig()
        r.vm.onEngineRestart()
        assertNotNull(r.vm.notice)
        r.vm.fitEq()
        assertNull(r.vm.notice, "a fit that worked clears the restart notice")
    }

    @Test fun theRestartNoticeGoesAwayAfterASuccessfulCall() {
        val r = rig()
        r.vm.onEngineRestart()
        assertNotNull(r.vm.notice)
        r.vm.setBands(12)
        assertNull(r.vm.notice)
    }

    @Test fun anExportErrorClearsAfterASuccessfulCopy() {
        val r = rig()
        r.bridge.failing += "export"
        assertFalse(runBlocking { r.vm.copyExport("apo") })
        assertNotNull(r.vm.error)
        r.bridge.failing -= "export"
        assertTrue(runBlocking { r.vm.copyExport("apo") })
        assertNull(r.vm.error)
    }

    @Test fun anExportErrorClearsAfterASuccessfulSave() {
        val r = rig()
        r.bridge.failing += "export"
        assertFalse(runBlocking { r.vm.saveExport("apo") })
        assertNotNull(r.vm.error)
        r.bridge.failing -= "export"
        assertTrue(runBlocking { r.vm.saveExport("apo") })
        assertNull(r.vm.error)
    }

    // ---- 4. a failed index load can be tried again

    @Test fun aFailedIndexLoadCanBeRetried() {
        val bridge = SearchBridge().apply { failing += "load_index" }
        val r = rig(bridge)
        assertFalse(r.vm.indexReady)
        assertTrue(r.vm.indexFailed && r.vm.canReindex, "Re-index is on again after a failure")
        assertNotNull(r.vm.error)
        bridge.failing.clear()
        r.vm.reindex()
        assertTrue(r.vm.indexReady)
        assertFalse(r.vm.indexFailed)
        assertNull(r.vm.error)
        assertEquals(2, bridge.callsOf("load_index").size)
    }

    @Test fun reindexIsOffWhileTheFirstLoadRuns() {
        val r = Rig(bridge = SearchBridge()).also { rigs += it }   // not started
        assertFalse(r.vm.canReindex)
    }

    // ---- 6. the fit time, 7. the kind's noun

    @Test fun theFitTimeIsKept() {
        val r = rig()
        assertNull(r.vm.fitSeconds)
        r.vm.fitEq()
        assertNotNull(r.vm.fitSeconds)
    }

    @Test fun theRestartNoticeNamesTheKindsModels() {
        val iem = rig(kind = "iem")
        iem.vm.onEngineRestart()
        assertTrue("IEMs" in iem.vm.notice!!, iem.vm.notice)
        val hp = rig(bridge = SearchBridge().apply { state = state.copy(nounPlural = "headphones") }, kind = "headphone")
        hp.vm.onEngineRestart()
        assertTrue("headphones" in hp.vm.notice!! && "IEMs" !in hp.vm.notice!!, hp.vm.notice)
        // before the engine has said anything the name comes from the kind
        val cold = Rig(bridge = SearchBridge().apply { failing += "state" }, kind = "headphone").also { rigs += it }.started()
        cold.vm.onEngineRestart()
        assertTrue("headphones" in cold.vm.notice.orEmpty(), cold.vm.notice)
    }

    // ---- 8. one list of preset kinds

    @Test fun thePresetKindsAreOneSharedList() {
        assertEquals(listOf("", "iem", "headphone"), app.squigmatch.shared.match.ui.SAVE_KINDS.map { it.first })
    }

    // ---- the view model API the UIs do not use any more is gone; what they need stays
    @Test fun theRemainingPureHelpersStillWork() {
        assertEquals("Fit EQ  \u00b7  placebo strength", fitButtonLabel(40, 30))
        assertEquals("Fit EQ", fitButtonLabel(10, 30))
        assertTrue(changedMoreOptions(Settings(agreement = false), Settings()).contains("Reviewer agreement"))
    }

    // ---- B4.0: restart notice survives discovering call & failed replay re-enables Re-index

    @Test fun restartNoticeSurvivesTheCallThatTriggeredRestart() {
        lateinit var holder: MatchViewModel
        val b = object : FakeBridge() {
            var trigger = true
            override fun call(fn: String, args: List<Any?>): String {
                if (trigger && fn == "set_settings") {
                    trigger = false
                    holder.onEngineRestart()
                }
                return super.call(fn, args)
            }
        }
        val r = rig(bridge = b)
        holder = r.vm
        r.vm.setBands(12)
        assertNotNull(r.vm.notice, "the call that discovered the restart must not wipe the restart notice")
        r.vm.setBands(14)
        assertNull(r.vm.notice, "a subsequent call clears the restart notice")
    }

    @Test fun aFailedRestartReplayReenablesReindex() {
        val r = rig()
        r.bridge.failing += "load_index"
        r.vm.onEngineRestart()
        assertFalse(r.vm.indexReady)
        assertTrue(r.vm.indexFailed, "failed replay must mark indexFailed so Re-index stays enabled")
        assertTrue(r.vm.canReindex)
        assertNotNull(r.vm.notice)
    }
}
