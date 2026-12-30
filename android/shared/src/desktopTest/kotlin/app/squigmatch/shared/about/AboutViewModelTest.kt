package app.squigmatch.shared.about

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.platform.UrlOpener
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AboutViewModelTest {
    private val page = "https://github.com/3nz0fred/squigmatch/releases/tag/v9.9.0"
    private val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, List<Any?>>>())
    private val opened = mutableListOf<String>()
    private var pageUrl = page
    private var broken = false
    private var hold: CountDownLatch? = null
    private val asked = CountDownLatch(1)
    private var holdStatus: CountDownLatch? = null
    private val statusAsked = CountDownLatch(1)
    private var checkFails = false
    private var browser = true
    private val downloading = CountDownLatch(1)
    private var holdDownload: CountDownLatch? = null
    @Volatile private var downloaded = true
    private var downloadError: String? = null
    private var installError: String? = null

    private val engine = Engine(object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            if (broken) throw Engine.EngineError("The engine stopped.")
            return when (fn) {
                "about_info" -> """{"version":"9.1.0","licence":"MIT","repo_url":"https://github.com/3nz0fred/squigmatch","notices":"https://github.com/3nz0fred/squigmatch/blob/main/THIRD_PARTY_NOTICES.md"}"""
                "update_check" -> {
                    asked.countDown()
                    if (args[0] == "stable") hold?.await(10, TimeUnit.SECONDS)
                    if (checkFails) return """{"current":"9.1.0","available":false,"failed":true,"message":"Couldn't check for updates: GitHub could not be reached."}"""
                    """{"current":"9.1.0","available":true,"version":"9.9.0","page_url":"$pageUrl","message":"SquigMatch 9.9.0 is available."}"""
                }
                "hw_catalogue_status" -> { statusAsked.countDown(); holdStatus?.await(10, TimeUnit.SECONDS); """{"version":0,"source":"built-in","devices":0,"checked":null,"error":null,"skipped":[]}""" }
                "hw_catalogue_refresh" -> """{"version":7,"source":"downloaded","devices":3,"checked":"2026-12-20T10:00:00Z","error":null,"skipped":[]}"""
                "update_download" -> {
                    downloading.countDown(); holdDownload?.await(10, TimeUnit.SECONDS)
                    downloadError?.let { throw Engine.EngineError(it) }
                    """{"ready":$downloaded,"version":"${args[2]}"}"""
                }
                "update_progress" -> """{"done":45000000,"total":124000000}"""
                "update_cancel" -> { downloaded = false; holdDownload?.countDown(); "null" }
                "update_install" -> { installError?.let { throw Engine.EngineError(it) }; """{"started":true,"version":"9.9.0"}""" }
                else -> error("unexpected $fn")
            }
        }
    })
    private val settings = inMemoryPlatformServices().settings.appSettings()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val urls = object : UrlOpener { override fun open(url: String): Boolean { opened += url; return browser } }
    private val vm = AboutViewModel(engine, scope, Dispatchers.IO, settings, urls)

    private fun settle() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
    private fun named(fn: String) = calls.filter { it.first == fn }.map { it.second }

    private val installed = AboutViewModel(engine, scope, Dispatchers.IO, settings, urls, installedIn = "C:/apps/SquigMatch Preview", pollMs = 10)
    private fun until(test: (AboutUi) -> Boolean) = runBlocking { withTimeout(5_000) { installed.ui.first(test) } }

    @Test fun anUpdateIsDownloadedAndInstalledOnlyWhenAsked() {
        installed.onStart(); settle()
        assertTrue(named("update_download").isEmpty())
        installed.download(); settle()
        assertEquals(listOf(listOf<Any?>("stable", DESKTOP_ASSET, "9.9.0")), named("update_download"))
        assertEquals("9.9.0", installed.ui.value.ready)
        assertFalse(installed.ui.value.installing)
        installed.download(); settle()
        assertEquals(1, named("update_download").size, "what is ready is not fetched again")
        installed.restartAndUpdate()
        assertTrue(installed.ui.value.installing)
        assertTrue(named("update_install").isEmpty(), "only at the end of closing")
        assertTrue(installed.install())
        assertEquals(listOf(listOf<Any?>("C:/apps/SquigMatch Preview")), named("update_install"))
    }

    @Test fun keepingTheAppOpenInstallsNothing() {
        installed.check(); settle(); installed.download(); settle()
        installed.restartAndUpdate(); installed.forgetInstall()
        assertFalse(installed.ui.value.installing)
        assertEquals("9.9.0", installed.ui.value.ready)
    }

    @Test fun aRefusedInstallIsToldAndCanBeDownloadedAgain() {
        installed.check(); settle(); installed.download(); settle()
        installError = "SquigMatch is still writing."
        installed.restartAndUpdate()
        assertFalse(installed.install())
        val ui = installed.ui.value
        assertEquals(listOf<Any?>("SquigMatch is still writing.", false, null, true), listOf(ui.updateError, ui.installing, ui.ready, ui.reveal))
        installed.download(); settle()
        assertEquals("9.9.0", installed.ui.value.ready)
        assertNull(installed.ui.value.updateError)
    }

    @Test fun aDownloadShowsItsProgressAndCanBeCancelled() {
        holdDownload = CountDownLatch(1)
        installed.check(); settle(); installed.download()
        assertEquals(124_000_000L, until { it.downloading?.total != null }.downloading?.total)
        installed.check()
        assertEquals(1, named("update_check").size, "no check beside a download")
        installed.cancelDownload(); settle()
        assertEquals(listOf<Any?>(null, null, null), installed.ui.value.let { listOf(it.downloading, it.ready, it.updateError) })
    }

    @Test fun aFailedDownloadIsToldAndAnotherChannelForgetsIt() {
        downloadError = "The release's file list is not signed by SquigMatch."
        installed.check(); settle(); installed.download(); settle()
        assertEquals(downloadError, installed.ui.value.updateError)
        assertNull(installed.ui.value.ready)
        installed.setChannel("beta"); settle()
        assertNull(installed.ui.value.updateError)
        assertNull(installed.ui.value.update)
    }

    @Test fun aChannelChangeDuringADownloadCancelsIt() {
        holdDownload = CountDownLatch(1)
        installed.check(); settle(); installed.download()
        assertTrue(downloading.await(5, TimeUnit.SECONDS))
        installed.setChannel("beta"); settle()
        assertEquals(listOf<Any?>(null, null, null, null), installed.ui.value.let { listOf(it.downloading, it.ready, it.updateError, it.update) })
    }

    @Test fun aCopyThatWasNotInstalledOnlyOpensThePage() {
        vm.check(); settle(); vm.download(); vm.restartAndUpdate(); settle()
        assertTrue(named("update_download").isEmpty())
        assertFalse(vm.ui.value.installing)
        vm.showUpdate()
        assertEquals(listOf(page), opened)
        installed.check(); settle(); installed.showUpdate()
        assertEquals(1, opened.size)
        assertTrue(installed.ui.value.reveal)
    }

    @Test fun startingWithTheSwitchOnChecksWithTheFixedFileNameAndRefreshesTheDeviceListGently() {
        vm.onStart(); settle()
        assertEquals(listOf(listOf<Any?>("stable", DESKTOP_ASSET)), named("update_check"))
        assertEquals(listOf(listOf<Any?>(false)), named("hw_catalogue_refresh"), "not forced: the engine asks at most once a day")
        assertEquals("9.9.0", vm.ui.value.update?.version)
    }

    @Test fun startingWithTheSwitchOffAsksNothing() {
        settings.update { it.copy(checkUpdatesOnStart = false) }
        vm.onStart(); settle()
        assertTrue(calls.isEmpty(), "$calls")
        assertNull(vm.ui.value.update)
    }

    @Test fun aFileNameThatIsNotQtsIsUsed() {
        assertFalse(DESKTOP_ASSET in listOf("SquigMatch.exe", "SquigMatch-Setup.exe", "squigmatch-cli.exe", "SquigMatch.py", "SquigMatch.apk"))
    }

    @Test fun nothingButTheReleaseInformationAndTheDeviceListIsAskedFor() {
        vm.load(); vm.onStart(); vm.check(); vm.checkDevices(); settle()
        assertEquals(setOf("about_info", "update_check", "hw_catalogue_status", "hw_catalogue_refresh"), calls.map { it.first }.toSet())
    }

    @Test fun checkNowSaysWhatCameBackAndCheckingDevicesForcesIt() {
        vm.load(); vm.check(); vm.checkDevices(); settle()
        assertEquals("9.1.0", vm.ui.value.info?.version)
        assertEquals("SquigMatch 9.9.0 is available.", vm.ui.value.message)
        assertFalse(vm.ui.value.checking)
        assertEquals(listOf(listOf<Any?>(true)), named("hw_catalogue_refresh"))
        assertEquals(7, vm.ui.value.catalogue?.version)
    }

    @Test fun aStatusThatArrivesAfterTheRefreshDoesNotReplaceItsList() {
        val latch = CountDownLatch(1).also { holdStatus = it }
        vm.load()
        assertTrue(statusAsked.await(10, TimeUnit.SECONDS))
        vm.checkDevices()
        runBlocking { withTimeout(10_000) { vm.ui.first { it.catalogue?.version == 7 } } }
        latch.countDown(); settle()
        assertEquals(7, vm.ui.value.catalogue?.version)
        assertEquals("9.1.0", vm.ui.value.info?.version, "the rest of what was read is kept")
    }

    @Test fun aPageThatWouldNotOpenIsStillSaidWhenSettingsReadsAgain() {
        browser = false
        vm.check(); settle()
        assertFalse(vm.openUpdate())
        vm.load(); settle()
        assertNotNull(vm.ui.value.linkError)
        vm.dismissLinkError()
        assertNull(vm.ui.value.linkError)
    }

    @Test fun aFailedCheckKeepsTheUpdateAlreadyFound() {
        vm.check(); settle()
        checkFails = true
        vm.check(); settle()
        assertEquals("9.9.0", vm.ui.value.update?.version)
        assertEquals("Couldn't check for updates: GitHub could not be reached.", vm.ui.value.message)
    }

    @Test fun theChosenChannelIsSavedAndUsed() {
        vm.setChannel("beta"); vm.check(); settle()
        assertEquals("beta", settings.settings.value.updateChannel)
        assertEquals("beta", named("update_check").single()[0])
    }

    @Test fun anAnswerForTheOldChannelIsDropped() {
        val latch = CountDownLatch(1).also { hold = it }
        vm.check()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        vm.setChannel("beta")
        assertFalse(vm.ui.value.checking)
        latch.countDown(); settle()
        assertNull(vm.ui.value.update)
        assertNull(vm.ui.value.message)
    }

    @Test fun aFoundUpdateOpensItsReleasePage() {
        vm.check(); settle()
        vm.openUpdate()
        assertEquals(listOf(page), opened)
    }

    @Test fun onlyTheProjectsOwnPagesAreOpened() {
        for (bad in listOf("https://example.com/x", "http://github.com/3nz0fred/squigmatch", "https://github.com/3nz0fred/squigmatch-evil",
            "https://github.com/3nz0fred/squigmatch/../../x", "https://github.com/3nz0fred/squigmatch/%2e%2e/x", "https://github.com@example.com/3nz0fred/squigmatch")) {
            pageUrl = bad
            vm.check(); settle()
            vm.openUpdate()
        }
        assertTrue(opened.isEmpty(), "$opened")
        assertNotNull(vm.ui.value.linkError)
    }

    @Test fun theProjectAndNoticesPagesOpen() {
        vm.load(); settle()
        vm.openProject(); vm.openNotices()
        assertEquals(listOf("https://github.com/3nz0fred/squigmatch", "https://github.com/3nz0fred/squigmatch/blob/main/THIRD_PARTY_NOTICES.md"), opened)
    }

    @Test fun anEngineThatFailsIsSaidAfterCheckNowAndQuietAtStart() {
        broken = true
        vm.onStart(); settle()
        assertNull(vm.ui.value.message, "nothing was asked for")
        vm.check(); settle()
        assertEquals("Couldn't check for updates: The engine stopped.", vm.ui.value.message)
        assertFalse(vm.ui.value.checking)
    }
}
