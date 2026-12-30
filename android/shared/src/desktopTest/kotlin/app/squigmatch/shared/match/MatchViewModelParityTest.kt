package app.squigmatch.shared.match

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.FitOutcome
import app.squigmatch.shared.Limits
import app.squigmatch.shared.SavedItem
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.Settings
import app.squigmatch.shared.WishSettings
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.platform.InMemorySettingsStore
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.ShareOutcome
import app.squigmatch.shared.settings.Profile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What MainViewModel did on Android, now in the shared MatchViewModel, against a fake engine and fake platform services. */
class MatchViewModelParityTest {
    private val rigs = mutableListOf<Rig>()
    private fun rig(replay: ReplayPolicy = ReplayPolicy.Replay, store: InMemorySettingsStore = InMemorySettingsStore(), configure: Rig.() -> Unit = {}) =
        Rig(replay = replay, store = store).also { configure(it); rigs += it }.started()

    @AfterEach fun close() { rigs.forEach { it.close() } }

    private fun Rig.withState(s: EngineState) { bridge.state = s; vm.refreshState() }

    private val hit = SearchHit(id = 5, label = "Moondrop Blessing 2")

    @Test fun desktopOverlapStartsOnceEvenWhenTheWindowRequestsItsModelAgain() {
        val r = Rig().also { rigs += it }
        r.on { startDuringWindowCreation(); ensureStarted() }
        assertTrue(r.vm.indexReady)
        assertEquals(1, r.bridge.callsOf("load_index").size)
    }

    @Test fun desktopOverlapPreservesDefaultWritesBeforeTheIndex() {
        val store = InMemorySettingsStore().apply { putInt("default_bands", 12) }
        val r = Rig(store = store).also { rigs += it }
        r.on { startDuringWindowCreation() }
        val calls = r.bridge.names()
        assertTrue(calls.indexOf("set_settings") in 0 until calls.indexOf("load_index"))
        assertTrue(r.vm.indexReady)
    }

    @Test fun desktopOverlapKeepsTheInitialStateAndAllowsRetryAfterIndexFailure() {
        val r = Rig().also { rigs += it }
        r.bridge.failing += "load_index"
        r.on { startDuringWindowCreation() }
        assertNotNull(r.vm.state)
        assertTrue(r.vm.indexFailed && r.vm.canReindex)
        r.bridge.failing.clear()
        r.on { reindex() }
        assertTrue(r.vm.indexReady)
        assertEquals(2, r.bridge.callsOf("load_index").size)
    }

    // ---- profiles and start-up defaults, in the Android store

    @Test fun startUpDefaultsSavedByTheAndroidAppAreSentAfterTheIndexLoads() {
        val store = InMemorySettingsStore().apply {
            putInt("default_bands", 12); putBoolean("default_smooth", false); putString("default_device", "Generic")
            putBoolean("default_max_out", true); putString("default_tab", "headphone")
        }
        val r = rig(store = store)
        val sent = r.bridge.settingsSent().single()
        assertEquals(12, sent["n_bands"]!!.jsonPrimitive.int)
        assertEquals(false, sent["smoothing"]!!.jsonPrimitive.boolean)
        assertEquals("Generic", sent["device"]!!.jsonPrimitive.content)
        assertEquals(true, sent["max_out"]!!.jsonPrimitive.boolean)
        assertEquals("headphone", r.vm.defaults.tab)
        val names = r.bridge.names()
        assertTrue(names.indexOf("set_settings") < names.indexOf("load_index"), "defaults go in straight after the first state, before the index")
    }

    @Test fun startUpDefaultsThatMatchTheEngineSendNothing() {
        val store = InMemorySettingsStore().apply { putInt("default_bands", 10); putBoolean("default_smooth", true) }
        val r = rig(store = store)
        assertTrue(r.bridge.settingsSent().isEmpty())
    }

    @Test fun profilesAreSavedUnderTheAndroidKeyAndReadBack() {
        val r = rig()
        r.withState(r.bridge.state.copy(settings = Settings(nBands = 14, device = "Generic", maxOut = true, wish = WishSettings(nBands = 14))))
        r.vm.saveProfile("  Night  ")
        val saved = r.vm.profiles.single()
        assertEquals("Night", saved.name); assertEquals(1234L, saved.id); assertEquals(14, saved.bands)
        val text = r.store.getString("profiles")!!
        assertTrue("\"name\":\"Night\"" in text, "stored in the same key and JSON as the Android app: $text")
        assertEquals("Saved profile Night.", r.messages.last())
        // a new repository over the same store (a restart of the app) finds it
        assertEquals("Night", app.squigmatch.shared.settings.SettingsRepository(r.store).settings.value.profiles.single().name)
    }

    @Test fun profilesWrittenByTheOldAndroidAppLoad() {
        val store = InMemorySettingsStore().apply {
            putString("profiles", """[{"id":5,"name":"Old","bands":12,"device":"Generic","maxOut":true,"shelves":false,"layer":true,"prefs":{"tilt":1.0,"bass":2.0,"treble":0.0,"eargain":0.0}}]""")
        }
        val r = rig(store = store)
        val p = r.vm.profiles.single()
        assertEquals("Old", p.name); assertEquals(12, p.bands); assertEquals(2.0, p.prefs.bass)
        assertNull(p.limits); assertNull(p.targetCurve)
        r.vm.loadProfile(p)
        val sent = r.bridge.settingsSent().last()
        assertEquals(12, sent["n_bands"]!!.jsonPrimitive.int)
        assertFalse(sent.containsKey("limits"), "an older profile leaves the limits alone")
        assertEquals("Loaded Old.", r.messages.last())
    }

    @Test fun renamingAndDeletingAProfileIsSaved() {
        val r = rig()
        r.withState(r.bridge.state.copy(settings = Settings()))
        r.vm.saveProfile("A")
        val id = r.vm.profiles.single().id
        r.vm.renameProfile(id, " B ")
        assertEquals("B", r.vm.profiles.single().name)
        assertTrue("\"name\":\"B\"" in r.store.getString("profiles")!!)
        r.vm.deleteProfile(id)
        assertTrue(r.vm.profiles.isEmpty())
        assertEquals("[]", r.store.getString("profiles"))
    }

    @Test fun loadingAProfileThenLoadsItsTargetCurveUnlessItIsAlreadyThere() {
        val ref = CurveRef("Harman IE 2019", rig = "711")
        val r = rig()
        val p = Profile(id = 1, name = "P", bands = 8, targetCurve = ref)
        r.vm.loadProfile(p)
        assertEquals(1, r.bridge.callsOf("load_curve_ref").size)
        r.bridge.calls.clear()
        r.withState(r.bridge.state.copy(settings = Settings(targetCurve = ref)))
        r.bridge.calls.clear()
        r.vm.loadProfile(p)
        assertTrue(r.bridge.callsOf("load_curve_ref").isEmpty(), "the curve is already the target")
        assertTrue(r.bridge.callsOf("set_settings").isNotEmpty())
    }

    @Test fun noDefaultDeviceLeavesTheEnginesOwn() {
        val r = rig(store = InMemorySettingsStore().apply { putString("default_device", "") })
        assertTrue(r.bridge.settingsSent().isEmpty(), "an empty name is not a device")
        r.vm.setDefaultDevice("Generic"); r.vm.setDefaultDevice(null)
        assertNull(r.store.getString("default_device"))
    }

    @Test fun aProfileWhoseTargetCurveFailsSaysSo() {
        val r = rig()
        r.bridge.failing += "load_curve_ref"
        r.vm.loadProfile(Profile(id = 1, name = "P", targetCurve = CurveRef("Harman IE 2019", rig = "711")))
        assertTrue(r.messages.last().startsWith("Loaded P, but not its target curve Harman IE 2019."), r.messages.last())
    }

    @Test fun startUpDefaultSettersWriteTheAndroidKeys() {
        val r = rig()
        r.vm.setDefaultBands(20); r.vm.setDefaultSmooth(false); r.vm.setDefaultDevice("Generic"); r.vm.setDefaultTab("headphone")
        r.vm.setDefaultMaxOut(true); r.vm.setDefaultShelves(false); r.vm.setDefaultLayer(false)
        val s = r.store
        assertEquals(20, s.getInt("default_bands")); assertEquals(false, s.getBoolean("default_smooth"))
        assertEquals("Generic", s.getString("default_device")); assertEquals("headphone", s.getString("default_tab"))
        assertEquals(true, s.getBoolean("default_max_out")); assertEquals(false, s.getBoolean("default_shelves"))
        assertEquals(false, s.getBoolean("default_layer"))
        assertEquals(20, r.vm.defaults.bands)
    }

    // ---- favourites, Mine and the target curve list

    @Test fun favouriteAndMineToggleTheEnginesLists() {
        val r = rig()
        r.vm.toggleFavourite(Side.Source); r.vm.toggleMine(Side.Target)
        assertEquals(listOf("iem", "source", "favourites"), r.bridge.callsOf("toggle_list")[0].second)
        assertEquals(listOf("iem", "target", "owned"), r.bridge.callsOf("toggle_list")[1].second)
    }

    @Test fun starringATargetReordersTheLoadedCurveList() {
        val r = rig()
        r.vm.loadCurveList()
        assertEquals(2, r.vm.targetCurves.size)
        r.bridge.calls.clear()
        r.vm.toggleFavourite(Side.Target)
        assertTrue(r.bridge.names().contains("target_curve_list"))
        r.bridge.calls.clear()
        r.vm.toggleFavourite(Side.Source)
        assertFalse(r.bridge.names().contains("target_curve_list"), "only the target's stars change the curve list")
    }

    @Test fun theCurveListCanBeDownloadedAgain() {
        val r = rig()
        r.vm.loadCurveList()
        assertEquals(1, r.bridge.callsOf("target_curves").size, "already loaded: no second call")
        r.vm.loadCurveList(force = true)
        assertEquals(true, r.bridge.callsOf("target_curves").last().second.last())
    }

    // ---- import a measurement file

    @Test fun importingIntoAnEmptySideReplacesItWithoutAsking() {
        val r = rig { picker.nextText = PickedText("IEM left.txt", "20 80\n1000 90") }
        r.vm.importFile(Side.Source)
        assertNull(r.vm.pendingImport)
        val call = r.bridge.callsOf("load_local").single().second
        assertEquals(listOf("iem", "source", "IEM left", "20 80\n1000 90", "replace"), call)
        assertEquals(listOf("txt", "csv"), r.picker.opened.single().second)
    }

    @Test fun importingIntoAFilledSideAsksThenAddsToTheAverage() {
        val r = rig { picker.nextText = PickedText("b.csv", "data") }
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide())))
        r.vm.importFile(Side.Source)
        assertEquals(PendingImport(Side.Source, "b.csv", "data"), r.vm.pendingImport)
        assertTrue(r.bridge.callsOf("load_local").isEmpty())
        r.vm.confirmImport(stack = true)
        assertNull(r.vm.pendingImport)
        assertEquals("stack", r.bridge.callsOf("load_local").single().second.last())
    }

    @Test fun cancellingTheImportQuestionOrThePickerDoesNothing() {
        val r = rig { picker.nextText = PickedText("b.csv", "data") }
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide())))
        r.vm.importFile(Side.Source); r.vm.cancelImport()
        assertNull(r.vm.pendingImport)
        r.picker.nextText = null
        r.vm.importFile(Side.Target)
        assertTrue(r.bridge.callsOf("load_local").isEmpty())
    }

    @Test fun aTargetCurveIsReplacedByAnImportedFileWithoutAsking() {
        val r = rig { picker.nextText = PickedText("t.txt", "x") }
        r.withState(r.bridge.state.copy(sides = mapOf("target" to loadedSide()), settings = Settings(targetCurve = CurveRef("Harman"))))
        r.vm.importFile(Side.Target)
        assertEquals("replace", r.bridge.callsOf("load_local").single().second.last())
    }

    @Test fun anImportedFileIsReplayedWithItsTextAfterARestart() {
        val r = rig()
        r.vm.importLocal(Side.Source, "mine.txt", "20 80", stack = false)
        r.vm.importLocal(Side.Source, "more.txt", "20 82", stack = true)
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        val locals = r.bridge.callsOf("load_local").map { it.second }
        assertEquals(listOf(listOf("iem", "source", "mine", "20 80", "replace"), listOf("iem", "source", "more", "20 82", "stack")), locals)
    }

    @Test fun anUnreadableFileSetsTheErrorAndLeavesTheSideAlone() {
        val r = rig()
        r.bridge.failing += "load_local"
        r.vm.importLocal(Side.Source, "bad.txt", "nope", stack = false)
        assertEquals("load_local failed", r.vm.error)
        r.vm.errorShown()
        assertNull(r.vm.error)
    }

    // ---- export

    @Test fun savingAnExportGivesTheFilePickerTheEnginesFile() = runBlocking {
        val r = rig()
        r.withState(r.bridge.state.copy(curves = fittedCurves()))
        assertTrue(r.vm.saveExport(), "true: the sheet may close")
        val s = r.picker.saved.single()
        assertEquals("Match.txt", s.first); assertEquals("Preamp: -3 dB", s.second)
        assertEquals(listOf("iem", "apo"), r.bridge.callsOf("export").single().second)
        assertEquals("Saved Match.txt.", r.messages.last())
    }

    @Test fun aFailedSaveSaysSoAndKeepsTheSheetOpen() = runBlocking {
        val r = rig { picker.saveOutcome = SaveResult.Failed("disk full") }
        assertFalse(r.vm.saveExport("wavelet"))
        assertEquals("Could not save Match.txt.", r.messages.last())
        assertEquals("wavelet", r.bridge.callsOf("export").single().second.last())
    }

    @Test fun aCancelledSaveIsSilent() = runBlocking {
        val r = rig { picker.saveOutcome = SaveResult.Cancelled }
        assertFalse(r.vm.saveExport())
        assertTrue(r.messages.isEmpty())
    }

    @Test fun copyingAnExportPutsItOnTheClipboard() = runBlocking {
        val r = rig()
        assertTrue(r.vm.copyExport())
        assertEquals("Preamp: -3 dB", r.clipboard.text)
        assertEquals("Copied Match.txt to the clipboard.", r.messages.last())
    }

    @Test fun sharingSaysWhatTheShareSheetDid() = runBlocking {
        val r = rig()
        assertTrue(r.vm.shareExport())
        assertEquals("Shared Match.txt.", r.messages.last())
        r.sharer.outcome = ShareOutcome.CopiedInstead; assertTrue(r.vm.shareExport())
        assertTrue(r.messages.last().startsWith("There is no share sheet here"))
        r.sharer.outcome = ShareOutcome.Failed; assertFalse(r.vm.shareExport())
        assertEquals("Could not share Match.txt.", r.messages.last())
    }

    @Test fun anExportTheEngineRefusesShowsItsMessageAndWritesNothing() = runBlocking {
        val r = rig()
        r.bridge.failing += "export"
        assertFalse(r.vm.saveExport()); assertFalse(r.vm.copyExport())
        assertEquals("export failed", r.vm.error)
        assertTrue(r.picker.saved.isEmpty()); assertNull(r.clipboard.text)
    }

    @Test fun theExportFormatFollowsTheEnginesListAndTheUsersPick() {
        val r = rig()
        assertEquals("apo", r.vm.exportFormat)
        r.vm.chooseExportFormat("wavelet")
        assertEquals("wavelet", r.vm.exportFormat)
        r.vm.chooseExportFormat("gone")
        assertEquals("apo", r.vm.exportFormat, "a format the engine does not offer falls back to the first")
        assertEquals(listOf("apo", "wavelet"), r.vm.exportFormats.map { it.key })
    }

    // ---- the connected device and the lock

    private fun connectedState() = EngineState(
        connected = "KA15", devices = listOf("KA15", "Generic"),
        settings = Settings(device = "KA15", deviceConnected = true, bandCap = 5, shelvesLocked = true, locked = mapOf("boost" to "KA15", "shelves" to "KA15")),
    )

    /** The lock state the Fit card works from, built from the engine's state (the Fit card does this inline). */
    private fun lockOf(r: Rig): DeviceLock {
        val s = r.vm.state!!; val set = s.settings
        return DeviceLock(
            selected = set.device, connectedName = s.connected, connectedSelected = set.deviceConnected,
            options = deviceOptions(s.devices, s.connected), shelvesLocked = set.shelvesLocked, locked = set.locked,
            bandCap = set.bandCap, maxOut = set.maxOut,
        )
    }

    @Test fun theLockStateComesFromTheConnectedDevice() {
        val r = rig { bridge.state = connectedState() }
        val lock = lockOf(r)
        assertEquals(listOf("KA15 (connected)", "Generic"), lock.options)
        assertTrue(lock.connectedSelected)
        assertEquals("KA15", lock.limitLockedBy(LimitField.BOOST))
        assertNull(lock.limitLockedBy(LimitField.MIN))
        assertTrue(lock.anyLimitLocked && lock.limitedByDevice)
        assertEquals("Up to 5 bands \u00b7 limits set by the device", lock.connectedDetail)
        assertFalse(lock.bandChipEnabled(8)); assertTrue(lock.bandChipEnabled(5))
        assertEquals("Set by KA15: it doesn't have both low and high shelves.", lock.shelvesHint)
        assertEquals("Send to device", r.vm.sendLabel)
    }

    @Test fun maxOutHandsTheLimitsBackToTheUser() {
        val r = rig { bridge.state = connectedState().let { it.copy(settings = it.settings.copy(maxOut = true)) } }
        assertNull(lockOf(r).limitLockedBy(LimitField.BOOST))
        assertFalse(lockOf(r).anyLimitLocked)
    }

    @Test fun noDeviceMeansNoLockAndSendToDac() {
        val r = rig()
        val lock = lockOf(r)
        assertFalse(lock.limitedByDevice); assertNull(lock.connectedDetail); assertNull(lock.shelvesHint)
        assertEquals("Send to DAC", r.vm.sendLabel)
    }

    @Test fun theConnectedDevicePushWaitsForTheStartUpDefaultsThenReReadsTheState() {
        val r = Rig().also { rigs += it }
        r.vm.setConnectedDevice("""{"vid":1}""")
        assertTrue(r.bridge.callsOf("set_connected_device").isEmpty(), "nothing before the engine has started")
        r.bridge.state = connectedState()
        r.bridge.during = { fn -> if (fn == "set_connected_device") r.bridge.state = connectedState() }
        r.vm.start()
        val names = r.bridge.names()
        assertEquals("""{"vid":1}""", r.bridge.callsOf("set_connected_device").single().second.single())
        assertTrue(names.lastIndexOf("state") > names.indexOf("set_connected_device"), "state read again after the push")
        assertEquals("KA15", r.vm.state!!.connected)
    }

    @Test fun aConnectedDeviceThatCannotBePushedLeavesTheStateAlone() {
        val r = rig()
        r.bridge.failing += "set_connected_device"
        r.bridge.calls.clear()
        r.vm.setConnectedDevice(null)
        assertEquals(listOf("set_connected_device"), r.bridge.names())
        assertNull(r.vm.error)
    }

    @Test fun theConnectedDeviceIsPushedAgainAfterARestart() {
        val r = rig()
        r.vm.setConnectedDevice("""{"vid":1}""")
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        val names = r.bridge.names()
        assertTrue(names.indexOf("load_index") < names.indexOf("set_connected_device"))
    }

    @Test fun theDeviceListLabelIsStrippedBeforeItReachesTheEngine() {
        val r = rig()
        r.vm.setDevice("KA15 (connected)")
        assertEquals("KA15", r.bridge.settingsSent().last()["device"]!!.jsonPrimitive.content)
    }

    // ---- replay policy

    @Test fun noReplayPolicyNeverTouchesTheEngineOnRestart() {
        val r = rig(replay = ReplayPolicy.None)
        r.vm.pick(Side.Source, hit); r.vm.stack(Side.Source, SearchHit(6, "Y")); r.vm.setBands(12)
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        assertTrue(r.bridge.calls.isEmpty(), "no replay code runs: ${r.bridge.names()}")
        assertNull(r.vm.notice)
        assertTrue(r.vm.indexReady && r.vm.state != null, "the screen is left as it was")
    }

    @Test fun theReplayPolicyReplaysWhatWasDone() {
        val r = rig()
        r.vm.pick(Side.Source, hit); r.vm.setBands(12)
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        assertEquals(listOf("load_index", "load", "set_settings", "state"), r.bridge.names())
    }

    @Test fun aStepThatFailedIsNotReplayed() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide())))
        r.bridge.failing += "stack_add"
        r.vm.stack(Side.Source, SearchHit(6, "Y"))
        r.bridge.failing.clear()
        r.bridge.calls.clear()
        r.vm.onEngineRestart()
        assertEquals(0, r.bridge.names().count { it == "stack_add" })
        assertEquals(1, r.bridge.names().count { it == "load" })
    }

    @Test fun aSettingThatFailedIsNotReplayed() {
        val r = rig()
        r.bridge.failing += "set_settings"
        r.vm.setBands(999)
        r.bridge.failing.clear(); r.bridge.calls.clear()
        r.vm.onEngineRestart()
        assertTrue(r.bridge.callsOf("set_settings").isEmpty())
    }

    // ---- variants, stacking, every reviewer

    @Test fun aVariantReloadsTheSameEntryWithTheChosenVariantAndKeepsEveryReviewer() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide(every = true))))
        r.bridge.calls.clear()
        r.vm.setVariant(Side.Source, 1)
        assertEquals(listOf("iem", "source", 5, 1, true), r.bridge.callsOf("load").single().second)
    }

    @Test fun everyReviewerReloadsWithTheCurrentVariant() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide(variant = 1))))
        r.bridge.calls.clear()
        r.vm.setEvery(Side.Source, true)
        assertEquals(listOf("iem", "source", 5, 1, true), r.bridge.callsOf("load").single().second)
    }

    @Test fun aVariantOfASavedItemUsesTheNegativeSavedId() {
        val r = rig()
        r.withState(r.bridge.state.copy(saved = listOf(SavedItem(3, "My IEM", "owned"))))
        r.vm.loadSaved(Side.Source, SavedItem(3, "My IEM", "owned"))
        r.bridge.calls.clear()
        r.vm.setVariant(Side.Source, 1)
        assertEquals(-4, r.bridge.callsOf("load").single().second[2])
    }

    @Test fun variantAndEveryDoNothingForASideWithNoIndexEntry() {
        val r = rig()
        r.vm.setVariant(Side.Source, 1); r.vm.setEvery(Side.Source, true)
        r.vm.importLocal(Side.Source, "a.txt", "x", false)
        r.bridge.calls.clear()
        r.vm.setVariant(Side.Source, 1)
        assertTrue(r.bridge.callsOf("load").isEmpty())
    }

    @Test fun stackRemoveAndClearGoToTheEngineAndReplayInOrder() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide())))
        r.vm.stack(Side.Source, SearchHit(6, "Y"))
        r.vm.stackRemove(Side.Source, 1)
        assertEquals(listOf("iem", "source", 1), r.bridge.callsOf("stack_remove").single().second)
        r.bridge.calls.clear(); r.vm.onEngineRestart()
        assertEquals(listOf("load_index", "load", "stack_add", "stack_remove", "state"), r.bridge.names())
        r.vm.stackClear(Side.Source)
        assertEquals(1, r.bridge.callsOf("stack_clear").size)
        r.bridge.calls.clear(); r.vm.onEngineRestart()
        assertEquals(listOf("load_index", "state"), r.bridge.names(), "a cleared side has nothing to replay")
    }

    @Test fun stackAllNeedsALoadedSide() {
        val r = rig { bridge.state = EngineState() }
        r.vm.stackAll(Side.Source)
        assertTrue(r.bridge.callsOf("stack_all").isEmpty())
    }

    @Test fun stackingOnAnEmptySideJustLoads() {
        val r = rig { bridge.state = EngineState() }
        r.vm.stack(Side.Source, hit)
        assertTrue(r.bridge.callsOf("stack_add").isEmpty())
        assertEquals(1, r.bridge.callsOf("load").size)
    }

    @Test fun aSavedRowOnTheStackButtonSaysItOnlyReplaces() {
        val r = rig()
        r.vm.openBrowse(Side.Target)
        r.withState(r.bridge.state.copy(saved = listOf(SavedItem(2, "Mine", "owned"))))
        r.vm.pickRow(BrowseRow(label = "Mine", savedId = 2), stack = true)
        assertTrue(r.messages.last().startsWith("Stack from the index"))
        assertEquals(listOf("iem", "target", 2), r.bridge.callsOf("load_saved").single().second)
        assertNull(r.vm.browsing)
    }

    @Test fun theBrowserBrandListComesFromTheEngine() = runBlocking {
        val r = rig()
        assertEquals(listOf("Moondrop", "Truthear"), r.vm.browseBrands("all"))
        r.bridge.failing += "browse_brands"
        assertTrue(r.vm.browseBrands("all").isEmpty())
    }

    // ---- swap, curves, compare and the other hand-offs

    @Test fun swapIsRefusedWhileTheTargetIsACurve() {
        val r = rig { bridge.state = EngineState(settings = Settings(targetCurve = CurveRef("Harman"))) }
        r.vm.swap()
        assertTrue(r.bridge.callsOf("swap").isEmpty())
        assertTrue(r.messages.last().startsWith("Not swapped"))
    }

    @Test fun compareGetsTheIndexEntryWithItsVariantOrTheTargetCurve() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide(variant = 1))))
        assertEquals(CompareRequest.Entry("iem", 5, 1), r.vm.compareRequest(Side.Source))
        assertNull(r.vm.compareRequest(Side.Target))
        val ref = CurveRef("Harman IE 2019", rig = "711")
        r.withState(r.bridge.state.copy(settings = Settings(targetCurve = ref)))
        assertEquals(CompareRequest.Target("iem", ref), r.vm.compareRequest(Side.Target))
    }

    @Test fun compareOnASideItCannotFindAgainSaysSoAndSendsNoEvent() {
        val r = rig()
        r.vm.importLocal(Side.Source, "a.txt", "x", false)
        r.vm.openInCompare(Side.Source)
        assertEquals("Pick this from search or Browse to compare it.", r.messages.last())
        assertNull(nextEvent(r))
    }

    @Test fun compareOnAPickedSideHandsOffOnceWithItsName() {
        val r = rig()
        r.vm.pick(Side.Source, hit)
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide("Blessing 2"))))
        r.vm.openInCompare(Side.Source)
        assertEquals(MatchEvent.OpenCompare(CompareRequest.Entry("iem", 5, 0), "Blessing 2"), nextEvent(r))
        assertNull(nextEvent(r), "delivered once")
    }

    @Test fun editSaveAndSendAreHandOffsOnlyOnceThereIsAFit() {
        val r = rig()
        r.vm.editFit(); r.vm.saveFitAsPreset("A", "mine"); r.vm.sendToDevice()
        assertNull(nextEvent(r), "no fit yet")
        r.withState(r.bridge.state.copy(curves = fittedCurves(), settings = Settings(deviceConnected = true)))
        r.vm.editFit(); r.vm.saveFitAsPreset("A", "mine"); r.vm.sendToDevice()
        assertEquals(MatchEvent.EditFit("iem"), nextEvent(r))
        assertEquals(MatchEvent.SavePreset("iem", "A", "mine"), nextEvent(r))
        assertEquals(MatchEvent.SendToDevice("iem", toConnected = true), nextEvent(r))
    }

    @Test fun aCurveFromCompareGoesToTheChosenSide() {
        val r = rig()
        r.vm.useCompareCurve("c1", Side.Target)
        assertEquals(listOf("c1", "iem", "target"), r.bridge.callsOf("cmp_to_match").single().second)
    }

    private fun nextEvent(r: Rig): MatchEvent? = r.vm.pollEvent()

    // ---- what the page needs to know

    @Test fun thePlaceboHintAndFlagFollowTheBandCount() {
        val r = rig { bridge.state = EngineState(settings = Settings(nBands = 40), placebo = "More than 30 bands is placebo.", placeboBands = 30) }
        val s = r.vm.state!!
        assertTrue(s.settings.nBands > s.placeboBands); assertEquals("More than 30 bands is placebo.", s.placebo)
        assertEquals("Fit EQ  \u00b7  placebo strength", fitButtonLabel(s.settings.nBands, s.placeboBands))
        r.withState(EngineState(settings = Settings(nBands = 10)))
        val t = r.vm.state!!
        assertFalse(t.settings.nBands > t.placeboBands); assertEquals("Fit EQ", fitButtonLabel(t.settings.nBands, t.placeboBands))
    }

    @Test fun theFitIsOfferedOnlyWhenBothSidesAreChosen() {
        val r = rig()
        assertFalse(r.vm.canFit)
        assertTrue(r.vm.firstRun)
        r.withState(EngineState(sides = mapOf("source" to loadedSide(), "target" to loadedSide("T"))))
        assertTrue(r.vm.canFit); assertFalse(r.vm.firstRun)
        r.withState(EngineState(sides = mapOf("source" to loadedSide()), settings = Settings(targetCurve = CurveRef("Harman"))))
        assertTrue(r.vm.targetLoaded && r.vm.canFit, "a target curve counts as a target")
    }

    @Test fun nextStepsAreEnabledOnlyWithAFitAndNothingRunning() {
        val r = rig()
        assertFalse(r.vm.canUseFit)
        r.withState(r.bridge.state.copy(curves = fittedCurves()))
        assertTrue(r.vm.hasFit && r.vm.canUseFit)
    }

    @Test fun theMoreOptionsBadgeComparesWithTheUsersOwnDefaults() {
        val store = InMemorySettingsStore().apply { putBoolean("default_smooth", false) }
        val r = rig(store = store) { bridge.state = EngineState(settings = Settings(smoothing = false)) }
        val base = baselineSettings(r.vm.defaults)
        assertTrue(changedMoreOptions(r.vm.state!!.settings, base).isEmpty(), "smoothing off is the user's own default")
        r.withState(EngineState(settings = Settings(smoothing = false, agreement = false)))
        assertEquals(listOf("Reviewer agreement"), changedMoreOptions(r.vm.state!!.settings, base))
    }

    // ---- settings, fit and stop

    @Test fun everySettingGoesToTheEngineUnderItsOwnKey() {
        val r = rig()
        r.vm.setBands(15); r.vm.setShelves(false); r.vm.setMaxOut(true); r.vm.setLayer(false); r.vm.setSmoothing(false)
        r.vm.setAgreement(false); r.vm.setRigComp(false); r.vm.setNormMode("frequency"); r.vm.setNormHz(2000)
        r.vm.setLimit(LimitField.BOOST, 9.0); r.vm.setPref("bass", 2.5); r.vm.resetPrefs()
        val keys = r.bridge.settingsSent().flatMap { it.keys }
        assertEquals(listOf("n_bands", "use_shelves", "max_out", "layer_prefs", "smoothing", "agreement", "rig_comp", "norm_mode", "norm_hz", "limits", "prefs", "prefs"), keys)
    }

    @Test fun aFailedFitShowsItsMessageAndKeepsTheState() {
        val r = rig()
        r.bridge.fitOutcome = FitOutcome(ok = false, message = "Nothing could be fitted here.")
        r.vm.fitEq()
        assertEquals("Nothing could be fitted here.", r.vm.error)
        assertFalse(r.vm.fitting)
    }

    @Test fun stoppingTheFitSaysSoAndTellsTheEngine() {
        val r = rig()
        r.vm.stopFit()
        assertEquals("Stopping\u2026", r.vm.status)
        assertEquals(1, r.bridge.callsOf("stop").size)
    }

    @Test fun aLoadShowsItsSideAsLoadingOnlyWhileTheCallRuns() {
        val r = rig()
        var during: Set<Side>? = null
        r.bridge.during = { fn -> if (fn == "load") during = r.vm.loading }
        r.vm.pick(Side.Source, hit)
        assertEquals(setOf(Side.Source), during)
        assertTrue(r.vm.loading.isEmpty())
    }

    @Test fun loadingKeepsTheEveryReviewerChoiceOfTheSide() {
        val r = rig()
        r.withState(r.bridge.state.copy(sides = mapOf("source" to loadedSide(every = true))))
        r.bridge.calls.clear()
        r.vm.pick(Side.Source, hit)
        assertEquals(true, r.bridge.callsOf("load").single().second.last())
    }
}
