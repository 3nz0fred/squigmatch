package app.squigmatch.desktop

import androidx.compose.ui.graphics.Color
import app.squigmatch.shared.chart.ChartColorStore
import app.squigmatch.shared.chart.SeriesKey
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.Limits
import app.squigmatch.shared.Prefs
import app.squigmatch.shared.eq.EDITOR_STORE
import app.squigmatch.shared.eq.SharedEqBand
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.putEditorEq
import app.squigmatch.shared.platform.DesktopSettingsFiles
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** The Qt app's settings, brought into the new app once. Everything in a temporary folder. */
class QtImportTest {
    private val root = Files.createTempDirectory("squigmatch-test-import").toFile()
    private val qt = File(root, "qt").apply { mkdirs() }
    private val home = File(root, "home").apply { mkdirs() }
    private val sample = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .map { File(it, "tests/data/qt_ui.json") }.first { it.exists() }.readText()

    @AfterEach fun cleanUp() { root.deleteRecursively() }

    private fun put(text: String) = File(qt, "ui.json").writeText(text)
    /** One start of the app: what is said, and what the app then has from the disk. */
    private fun start(): String? = importQtSettings(qt, home, DesktopSettingsFiles(File(home, "settings.json")), now = 100L)
    private fun settings(): AppSettings = DesktopSettingsFiles(File(home, "settings.json")).appSettings().settings.value
    private fun themes() = ThemeStore(File(home, "themes.json")).load().themes
    private fun mine(change: (AppSettings) -> AppSettings) = DesktopSettingsFiles(File(home, "settings.json")).appSettings().let { it.update(change); it.flush() }

    @Test fun everythingComesOverAndTheQtFileIsUntouched() {
        put(sample)
        val before = qt.listFiles()!!.associate { it.name to it.readBytes().toList() }
        assertEquals("Copied from your earlier SquigMatch app: start-up defaults, 1 profile, 1 colour theme, your look, update settings, the EQ in the editor.", start())
        assertEquals("EQ from the earlier app" to listOf(SharedEqBand("LSC", 105.0, 3.0, 0.7), SharedEqBand("PK", 2500.0, -1.5, 2.0, enabled = false)), editor().eq.let { it.title to it.bands })
        assertEquals(-3.0, editor().eq.preamp)
        val s = settings()
        assertEquals(Defaults("headphone", smooth = false, bands = 13, device = "Generic", maxOut = true, shelves = false), s.defaults)
        assertEquals(listOf(Profile(
            100L, "Night", 14, "Generic", maxOut = true, shelves = false, layer = false, prefs = Prefs(-0.5, 3.0, 1.0, 0.5),
            limits = Limits(30.0, 12000.0, 9.0, -15.0, 7.5, 7000.0, 4.0), smoothing = false, agreement = true,
            targetCurve = CurveRef("Harman IE 2019", rig = "711", baseUrl = "https://example.com/"),
        )), s.profiles)
        assertEquals(listOf("black", "glass", "custom:Dusk", true, "beta", false), listOf(s.theme, s.style, s.themeId, s.themeChosen, s.updateChannel, s.checkUpdatesOnStart))
        assertEquals(listOf(ThemeSpec("Dusk", "#AA5522", contrast = "high", variant = "colourful", level = 2)), themes())
        assertEquals(before, qt.listFiles()!!.associate { it.name to it.readBytes().toList() })
    }

    /** The editor as the app opens it at its next start. */
    private fun editor() = SharedEqEditorViewModel(
        Engine(object : EngineBridge { override fun call(fn: String, args: List<Any?>) = "{}" }), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
        store = DesktopSettingsFiles(File(home, "settings.json")).open(EDITOR_STORE),
    ).ui.value

    @Test fun theEqAlreadyInTheEditorStays() {
        DesktopSettingsFiles(File(home, "settings.json")).open(EDITOR_STORE).let { putEditorEq(it, EqDocument(-1.0, listOf(EqBandDto(gain = 1.0))), "Mine") }
        put(sample)
        assertFalse(start()!!.contains("editor"))
        assertEquals("Mine", editor().eq.title)
    }

    @Test fun flatEditorLayoutsStillHaveFrequenciesTypesAndBypassStates() {
        val source = """{"manual_eq":{"preamp":0,"bands":[{"type":"LSC","fc":88,"gain":0,"q":0.75,"enabled":false},{"type":"PK","fc":1520,"gain":0,"q":2}]}}"""
        put(source)
        assertTrue(start()!!.contains("editor"))
        assertNull(start())
        assertEquals(listOf(SharedEqBand("LSC", 88.0, 0.0, 0.75, enabled = false), SharedEqBand("PK", 1520.0, 0.0, 2.0)), editor().eq.bands)
        assertEquals(source, File(qt, "ui.json").readText())
    }

    private fun colours() = ChartColorStore(DesktopSettingsFiles(File(home, "settings.json")).open(ChartColorStore.FILE))

    @Test fun usbVisibilityIsImportedOnceAndAnExplicitOffStillWins() {
        put("""{"device_show_all_usb":true}""")
        assertTrue(start()!!.contains("USB list visibility"))
        assertTrue(settings().showAllUsb)
        mine { it.copy(showAllUsb = false) }
        assertNull(start())
        assertFalse(settings().showAllUsb)
        home.listFiles()!!.forEach { it.deleteRecursively() }
        mine { it.copy(showAllUsb = true) }
        mine { it.copy(showAllUsb = false) }
        assertNull(start())
        assertFalse(settings().showAllUsb)
    }

    @Test fun allFiveQtCurveKeysBecomeOpaqueColours() {
        put("""{"graph_colours":{"source":"#123abc","target":"#ABCDEF","post":"#000000","eq":"#FFFFFF","error":"#c0FFee"}}""")
        assertTrue(start()!!.contains("curve colours"))
        assertEquals(mapOf(SeriesKey.SOURCE to Color(0xFF123ABC), SeriesKey.TARGET to Color(0xFFABCDEF),
            SeriesKey.POST to Color(0xFF000000), SeriesKey.EQ to Color(0xFFFFFFFF), SeriesKey.ERROR to Color(0xFFC0FFEE)), colours().load())
        colours().save(emptyMap())
        assertNull(start())
        assertTrue(colours().load().isEmpty())
    }

    @Test fun existingColoursAndExplicitResetAreRespected() {
        for (mine in listOf(mapOf(SeriesKey.EQ to Color.Red), emptyMap())) {
            home.listFiles()!!.forEach { it.deleteRecursively() }
            colours().save(mine)
            put("""{"graph_colours":{"eq":"#345678","post":"#456789"}}""")
            assertNull(start())
            assertEquals(mine, colours().load())
        }
    }

    @Test fun brokenCurveColoursDoNotSpoilOtherChoices() {
        put("""{"graph_colours":{"source":"#123abc","target":"#FF","eq":42,"post":"#GGGGGG","unknown":"#456789"}}""")
        assertTrue(start()!!.contains("left out"))
        assertEquals(mapOf(SeriesKey.SOURCE to Color(0xFF123ABC)), colours().load())
    }

    @Test fun anEmptyOrDamagedEqIsLeftOut() {
        put("""{"manual_eq":{"preamp":0.0,"bands":[]}}""")
        assertNull(start())
        home.listFiles()!!.forEach { it.deleteRecursively() }
        for (bad in listOf("""{"bands":[{"type":"PK","fc":"x","gain":1,"q":1}]}""", """{"preamp":1}""", """{"bands":[{"type":"XX","fc":1,"gain":1,"q":1}]}""")) {
            put("""{"manual_eq":$bad}""")
            assertEquals("1 saved item there could not be read and was left out.", start(), bad)
            home.listFiles()!!.forEach { it.deleteRecursively() }
        }
    }

    @Test fun itRunsOnce() {
        put(sample); start()
        mine { it.copy(profiles = emptyList(), defaults = Defaults()) }
        assertNull(start())
        assertEquals(emptyList<Profile>(), settings().profiles)
        assertEquals(Defaults(), settings().defaults)
    }

    @Test fun whatWasSetHereStays() {
        put(sample)
        mine { it.copy(defaults = Defaults(bands = 20, shelves = true), theme = "light", themeId = "forest", themeChosen = true, updateChannel = "beta", profiles = listOf(Profile(500, "Night", bands = 5))) }
        mine { it.copy(updateChannel = "stable") }      // chosen on purpose, although it is also what nobody chose
        ThemeStore(File(home, "themes.json")).save(listOf(ThemeSpec("dusk", "#112233")))
        start()
        val s = settings()
        assertEquals(Defaults("headphone", smooth = false, bands = 20, device = "Generic", maxOut = true, shelves = true), s.defaults)
        assertEquals(listOf(Profile(500, "Night", bands = 5)), s.profiles)
        assertEquals(listOf("light", "current", "forest", "stable"), listOf(s.theme, s.style, s.themeId, s.updateChannel))
        assertEquals(mapOf("dusk" to "#112233", "Dusk copy" to "#AA5522"), themes().associate { it.name to it.seed })
    }

    @Test fun theChosenThemeFollowsItsNewName() {
        put(sample)
        ThemeStore(File(home, "themes.json")).save(listOf(ThemeSpec("Dusk", "#112233")))
        start()
        assertEquals("custom:Dusk copy", settings().themeId)
    }

    @Test fun noQtAppLeavesNothingBehind() {
        assertNull(start())
        assertEquals(0, home.listFiles()!!.size)
        put(sample)                                     // it is still offered when there is one later
        assertTrue(start()!!.startsWith("Copied"))
    }

    @Test fun aFileThatIsNotSettingsIsSaidOnce() {
        for (text in listOf("", "{", "[1]", "null")) {
            home.listFiles()!!.forEach { it.delete() }
            put(text)
            assertEquals("The settings of your earlier SquigMatch app could not be read, so they were not copied.", start(), text)
            assertNull(start())
            assertEquals(AppSettings(), settings())
        }
    }

    @Test fun badPartsAreLeftOutAndTheRestComesOver() {
        put("""{"defaults":{"tab":"nope","device":"","bands":500,"max_out":"yes","shelves":false},"theme":"pink","style":7,"theme_id":"gone","update_channel":"nightly","check_updates":"no",
            "profiles":{"Good":{"bands":12},"  ":{"bands":3},"List":[1],"Text":{"bands":"12"},"Many":{"bands":101},"Limits":{"limits":{"q":"high"}},"NaN":{"prefs":{"bass":NaN}}},
            "custom_themes":{"No seed":{"mode":"dark"},"Text":"x"},"something_new":{"a":1}}""")
        assertEquals("Copied from your earlier SquigMatch app: start-up defaults, 1 profile. 8 saved items there could not be read and were left out.", start())
        val s = settings()
        assertEquals(Defaults(shelves = false), s.defaults)
        assertEquals(listOf(Profile(100L, "Good", bands = 12)), s.profiles)
        assertEquals(AppSettings(defaults = s.defaults, profiles = s.profiles), s)
        assertFalse(File(home, "themes.json").exists())
    }

    @Test fun qtsStandardColoursAreSlate() {
        put("""{"theme_id":""}"""); start()
        assertEquals("default" to true, settings().themeId to settings().themeChosen)
    }

    @Test fun nothingOfInterestSaysNothingAndIsDone() {
        put("""{"compare_last":{}}""")
        assertNull(start())
        put(sample)
        assertNull(start())
    }

    @Test fun aSaveThatFailsIsTriedAgainWithoutDoubles() {
        put(sample)
        File(home, "settings.json.tmp").mkdirs()        // the settings can't be written, the themes can
        assertTrue(start()!!.startsWith("The settings of your earlier SquigMatch app could not be saved here."))
        assertEquals(listOf("Dusk"), themes().map { it.name })
        assertEquals(AppSettings(), settings())
        File(home, "settings.json.tmp").delete()
        assertTrue(start()!!.startsWith("Copied"))
        assertEquals(listOf("Dusk"), themes().map { it.name })
        assertEquals("custom:Dusk", settings().themeId)
        assertEquals(1, settings().profiles.size)
        assertNull(start())
    }

    @Test fun themesThatCannotBeSavedAreTriedAgain() {
        put(sample)
        File(home, "themes.json.tmp").mkdirs()
        assertTrue(start()!!.contains("could not be saved here"))
        assertFalse(File(home, "settings.json").exists())
        File(home, "themes.json.tmp").delete()
        assertTrue(start()!!.startsWith("Copied"))
    }

    /** Settings that can't be read look like none; the import must not take that as "nothing set". */
    @Test fun settingsInUseByAnotherProgramAreLeftAlone() {
        put(sample)
        mine { it.copy(defaults = Defaults(bands = 20)) }
        val before = File(home, "settings.json").readBytes().toList()
        RandomAccessFile(File(home, "settings.json"), "rw").use { f ->
            f.channel.lock().use { assertNull(start()) }
        }
        assertEquals(before, File(home, "settings.json").readBytes().toList())
        start()
        assertEquals(20, settings().defaults.bands)
        assertEquals("headphone", settings().defaults.tab)
    }

    @Test fun aQtFileInUseIsTriedAgainNextTime() {
        put(sample)
        RandomAccessFile(File(qt, "ui.json"), "rw").use { f -> f.channel.lock().use { assertNull(start()) } }
        assertTrue(start()!!.startsWith("Copied"))
    }
}
