package app.squigmatch.android.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VersionTest {

    private fun v(text: String): Version = Version.parse(text)!!

    private fun release(tag: String, prerelease: Boolean = false, draft: Boolean = false, apk: Boolean = true) =
        GitHubRelease(
            tagName = tag, prerelease = prerelease, draft = draft, htmlUrl = "https://example.test/$tag",
            assets = if (apk) listOf(GitHubAsset("SquigMatch.apk", "https://example.test/$tag.apk", 1000)) else emptyList(),
        )

    @Test
    fun betasSortBeforeTheFinalRelease() {
        assertTrue(v("8.2.0-beta.1") < v("8.2.0-beta.2"))
        assertTrue(v("8.2.0-beta.2") < v("8.2.0"))
        assertFalse(v("8.2.0") < v("8.2.0-beta.2"))
    }

    @Test
    fun aNewerMinorBeatsABetaOfTheOlderOne() {
        assertTrue(v("8.1.0") < v("8.2.0-beta.1"))
        assertTrue(v("8.1.9") < v("8.2.0-beta.1"))
    }

    @Test
    fun numericLabelsCompareAsNumbers() {
        assertTrue(v("8.2.0-beta.9") < v("8.2.0-beta.10"))
    }

    @Test
    fun aLeadingVIsIgnored() {
        assertEquals(0, v("v8.2.0").compareTo(v("8.2.0")))
    }

    @Test
    fun garbageIsNotAVersion() {
        assertNull(Version.parse("latest"))
        assertNull(Version.parse("8.x.0"))
        assertNull(Version.parse("8.2.0-"))
    }

    @Test
    fun onlyNewerThanInstalledIsOffered() {
        val beta = toRelease(release("v8.2.0-beta.1", prerelease = true))!!
        assertTrue(isNewer(beta, "8.1.0"))
        assertFalse(isNewer(beta, "8.2.0-beta.1"))
        assertFalse(isNewer(beta, "8.2.0-beta.2"))
        assertFalse(isNewer(beta, "not a version"))
    }

    @Test
    fun stableChannelTakesTheNewestNonPrerelease() {
        val releases = listOf(
            release("v8.2.0-beta.2", prerelease = true),
            release("v8.1.0"),
            release("v8.0.1"),
            release("v8.2.0-beta.1", prerelease = true),
        )
        assertEquals("8.1.0", pickRelease(releases, CHANNEL_STABLE)!!.version)
    }

    @Test
    fun betaChannelTakesTheNewestOverall() {
        val releases = listOf(
            release("v8.2.0-beta.2", prerelease = true),
            release("v8.1.0"),
            release("v8.2.0-beta.1", prerelease = true),
        )
        assertEquals("8.2.0-beta.2", pickRelease(releases, CHANNEL_BETA)!!.version)
    }

    @Test
    fun draftsAndReleasesWithoutAnApkAreSkipped() {
        val releases = listOf(
            release("v9.0.0", draft = true),
            release("v8.9.0", apk = false),
            release("v8.1.0"),
        )
        assertEquals("8.1.0", pickRelease(releases, CHANNEL_BETA)!!.version)
        assertNull(pickRelease(listOf(release("v8.9.0", apk = false)), CHANNEL_STABLE))
    }

    @Test
    fun parsesGitHubJson() {
        val text = """
            [{"tag_name":"v8.2.0-beta.1","prerelease":true,"draft":false,"html_url":"https://example.test/r",
              "published_at":"2026-11-01","assets":[{"name":"SquigMatch.apk",
              "browser_download_url":"https://example.test/a.apk","size":12345,"id":7}]}]
        """.trimIndent()
        val parsed = parseReleases(text)
        assertEquals(1, parsed.size)
        val release = pickRelease(parsed, CHANNEL_BETA)!!
        assertEquals("8.2.0-beta.1", release.version)
        assertEquals("https://example.test/a.apk", release.apkUrl)
        assertEquals(12345L, release.apkSize)
        assertTrue(release.prerelease)
    }
}
