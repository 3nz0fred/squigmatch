package app.squigmatch.shared.match

import app.squigmatch.shared.Limits
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.Prefs
import app.squigmatch.shared.Settings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowLogicTest {
    // ---- back stack
    @Test
    fun startsAtMatchAndCannotPop() {
        val s = NavStack()
        assertEquals(Route.Match, s.current)
        assertNull(s.pop())
    }

    @Test
    fun tabsStartOverFromMatch() {
        val s = NavStack().selectTab(Route.Editor).selectTab(Route.Device)
        assertEquals(listOf(Route.Match, Route.Device), s.entries)
        assertEquals(Route.Match, s.pop()!!.current)
        assertEquals(listOf(Route.Match), s.selectTab(Route.Match).entries)
    }

    @Test
    fun selectingTheCurrentTabChangesNothing() {
        val s = NavStack().selectTab(Route.Presets)
        assertEquals(s, s.selectTab(Route.Presets))
    }

    @Test
    fun presetsToEditorAndBackReturnsToPresets() {
        val s = NavStack().selectTab(Route.Presets).go(Route.Editor)
        assertEquals(listOf(Route.Match, Route.Presets, Route.Editor), s.entries)
        assertEquals(Route.Editor, s.selectedTab)
        val back = s.pop()!!
        assertEquals(Route.Presets, back.current)
        assertEquals(Route.Match, back.pop()!!.current)
        assertNull(back.pop()!!.pop())
    }

    @Test
    fun goMovesARouteAlreadyInTheStackToTheTop() {
        val s = NavStack().selectTab(Route.Editor).go(Route.Presets).go(Route.Editor)
        assertEquals(listOf(Route.Match, Route.Presets, Route.Editor), s.entries)
        assertEquals(s, s.go(Route.Editor))
    }

    @Test
    fun settingsSitsOnTopOfATabAndBackReturnsToIt() {
        val s = NavStack().selectTab(Route.Device).go(Route.Settings)
        assertEquals(Route.Settings, s.current)
        assertEquals(Route.Device, s.selectedTab)
        assertEquals(Route.Device, s.pop()!!.current)
        // Picking a tab leaves Settings behind
        assertEquals(listOf(Route.Match, Route.Editor), s.selectTab(Route.Editor).entries)
    }

    @Test
    fun theStackSurvivesBeingEncoded() {
        val s = NavStack().selectTab(Route.Presets).go(Route.Editor).go(Route.Settings)
        assertEquals(s, NavStack.decode(s.encode()))
        assertEquals(NavStack(), NavStack.decode(emptyList()))
        assertEquals(NavStack(), NavStack.decode(listOf("Nowhere")))
        assertEquals(listOf(Route.Match, Route.Device), NavStack.decode(listOf("Match", "Bogus", "Device")).entries)
    }

    @Test
    fun onlyFourRoutesAreTabs() {
        assertEquals(listOf("Match", "Compare", "Editor", "Presets", "Device"), Route.entries.filter { it.isTab }.map { it.label })
    }

    @Test
    fun compareIsATabWhoseHandOffsComeBackToWhereTheyStarted() {
        val tab = NavStack().selectTab(Route.Compare)
        assertEquals(listOf(Route.Match, Route.Compare), tab.entries)
        assertEquals(Route.Compare, tab.selectedTab)
        // "Use as source" on a curve: Match on top of Compare, and Back returns to Compare
        val used = tab.go(Route.Match)
        assertEquals(Route.Match, used.current)
        assertEquals(Route.Compare, used.pop()!!.current)
        // "Compare" on a Match side: Compare pushed on Match, Back returns to Match
        val fromMatch = NavStack().go(Route.Compare)
        assertEquals(listOf(Route.Match, Route.Compare), fromMatch.entries)
        assertEquals(Route.Match, fromMatch.pop()!!.current)
        // Settings from Compare keeps Compare highlighted; the saved stack round-trips
        val settings = tab.go(Route.Settings)
        assertEquals(Route.Compare, settings.selectedTab)
        assertEquals(settings, NavStack.decode(settings.encode()))
    }

    // ---- per-kind state
    @Test
    fun eachKindKeepsItsOwnState() {
        val k = KindStates<String>()
        assertNull(k.swap("iem", "iem page", "headphone"))      // first visit to headphones: nothing kept
        assertEquals("iem page", k.swap("headphone", "hp page", "iem"))
        assertEquals("hp page", k.swap("iem", "iem page 2", "headphone"))
        assertEquals("iem page 2", k.peek("iem"))
    }

    // ---- what to write
    @Test
    fun onlyExistingSourcesAreListed() {
        assertEquals(emptyList<WriteSource>(), availableSources(false, emptySet(), false))
        assertEquals(
            listOf(WriteSource.EditorEq, WriteSource.IemFit, WriteSource.HeadphoneFit, WriteSource.Clipboard),
            availableSources(true, setOf("headphone", "iem"), true),
        )
        assertEquals(listOf(WriteSource.HeadphoneFit), availableSources(false, setOf("headphone"), false))
    }

    @Test
    fun theHandedOverSourceWinsWhileItExists() {
        val all = availableSources(true, setOf("iem"), false)
        assertEquals(WriteSource.IemFit, effectiveSource(WriteSource.IemFit, all))
        assertEquals(WriteSource.EditorEq, effectiveSource(null, all))
    }

    @Test
    fun aSourceThatNoLongerExistsFallsBack() {
        val onlyFit = availableSources(false, setOf("iem"), false)
        assertEquals(WriteSource.IemFit, effectiveSource(WriteSource.EditorEq, onlyFit))
        assertNull(effectiveSource(WriteSource.Clipboard, emptyList()))
    }

    @Test
    fun fitSourceFollowsTheKind() {
        assertEquals(WriteSource.IemFit, fitSourceOf("iem"))
        assertEquals(WriteSource.HeadphoneFit, fitSourceOf("headphone"))
    }

    @Test
    fun theWriteButtonSaysWhatGoesWhere() {
        assertEquals("Write Editor EQ to Slot 1", writeButtonLabel(WriteSource.EditorEq, "Slot 1"))
        assertEquals("Write last IEM fit to USER 2", writeButtonLabel(WriteSource.IemFit, "USER 2"))
        assertEquals("Nothing to write yet", writeButtonLabel(null, "Slot 1"))
        assertEquals("No slot can be written", writeButtonLabel(WriteSource.EditorEq, null))
    }

    // ---- "More options" badge
    @Test
    fun noBadgeAtTheDefaults() {
        assertFalse(hasChangedMoreOptions(Settings()))
        assertEquals(emptyList<String>(), changedMoreOptions(Settings()))
    }

    @Test
    fun theBadgeNamesWhatChanged() {
        val s = Settings(
            useShelves = false, normMode = "frequency", prefs = Prefs(bass = 2.0), limits = Limits(boost = 6.0),
            agreement = false, smoothing = false, rigComp = false, layerPrefs = false,
        )
        assertEquals(
            listOf(
                "Shelf filters", "Smooth first", "Reviewer agreement", "Level match", "711 ↔ 5128",
                "Advanced limits", "Your preferences", "Preference filters",
            ),
            changedMoreOptions(s),
        )
    }

    @Test
    fun essentialsDoNotCountAsChanged() {
        assertFalse(hasChangedMoreOptions(Settings(nBands = 30, maxOut = true, device = "Other")))
    }

    @Test
    fun theUsersOwnDefaultsAreTheBaseline() {
        val d = Defaults(shelves = false, smooth = false, layer = false)
        val base = baselineSettings(d)
        assertFalse(base.useShelves)
        assertFalse(hasChangedMoreOptions(base, base))
        // The engine's own defaults now differ from that baseline.
        assertTrue(hasChangedMoreOptions(Settings(), base))
        assertEquals(Settings(), baselineSettings(Defaults()))
    }

    // ---- fit button and step summary
    @Test
    fun fitNeedsBothSidesAndAnIdleReadyIndex() {
        assertTrue(canFit(true, true, false, true, false))
        assertTrue(canFit(true, false, true, true, false))   // a target curve is a target
        assertFalse(canFit(true, false, false, true, false))
        assertFalse(canFit(false, true, false, true, false))
        assertFalse(canFit(true, true, false, false, false))
        assertFalse(canFit(true, true, false, true, true))
    }

    @Test
    fun theStepOneSummaryNeedsBothNames() {
        assertEquals("Moondrop Aria → Harman IE", pickSummary("Moondrop Aria", "Harman IE"))
        assertNull(pickSummary("Moondrop Aria", ""))
        assertNull(pickSummary("", "Harman IE"))
    }
}
