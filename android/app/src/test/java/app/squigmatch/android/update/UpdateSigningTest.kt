package app.squigmatch.android.update

import app.squigmatch.shared.update.GitHubAsset
import app.squigmatch.shared.update.GitHubRelease
import app.squigmatch.shared.update.SIG_NAME
import app.squigmatch.shared.update.SUMS_NAME
import app.squigmatch.shared.update.hex
import app.squigmatch.shared.update.toRelease

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.security.MessageDigest

class UpdateSigningTest {
    private fun asset(name: String) = GitHubAsset(name, "https://example.test/$name", 10)

    @Test
    fun signedReleaseCarriesItsFileListAndSignature() {
        val r = toRelease(
            GitHubRelease(
                tagName = "v9.1.0",
                assets = listOf(asset("SquigMatch.apk"), asset(SUMS_NAME), asset(SIG_NAME)),
            ),
        )!!
        assertEquals("SquigMatch.apk", r.apkName)
        assertEquals("https://example.test/SHA256SUMS", r.sumsUrl)
        assertEquals("https://example.test/SHA256SUMS.sig", r.sigUrl)
    }

    @Test
    fun unsignedReleaseHasNoFileList() {
        val r = toRelease(GitHubRelease(tagName = "v8.0.0", assets = listOf(asset("SquigMatch.apk"))))!!
        assertNull(r.sumsUrl)
        assertNull(r.sigUrl)
    }

    @Test
    fun hexMatchesSha256sum() {
        // sha256("abc"), the FIPS 180-2 vector
        val digest = MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(digest))
    }
}
