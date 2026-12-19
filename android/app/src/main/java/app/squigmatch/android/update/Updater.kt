package app.squigmatch.android.update

import app.squigmatch.shared.update.GitHubRelease
import app.squigmatch.shared.update.Release
import app.squigmatch.shared.update.hex
import app.squigmatch.shared.update.parseReleases

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Talks to GitHub for releases and downloads the APK. Everything here blocks: call it from
 * Dispatchers.IO. The version and channel rules live in Releases.kt.
 */
object Updater {
    const val REPO_PAGE = "https://github.com/3nz0fred/squigmatch"
    private const val RELEASES_API = "https://api.github.com/repos/3nz0fred/squigmatch/releases?per_page=100"
    private const val TIMEOUT_MS = 15_000
    private const val APK_NAME = "SquigMatch.apk"

    /** The installed versionName, e.g. "8.1.0". */
    fun installedVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (e: PackageManager.NameNotFoundException) {
        "0"
    }

    fun fetchReleases(): List<GitHubRelease> {
        val conn = open(RELEASES_API, "application/vnd.github+json")
        try {
            if (conn.responseCode !in 200..299) throw IOException("GitHub answered ${conn.responseCode}")
            return parseReleases(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Downloads the release's APK to cacheDir/updates/SquigMatch.apk, but only keeps it if the release's signed
     * SHA256SUMS lists it with the same hash, as the Windows updater does. [expectedSha256] checks the list's
     * Ed25519 signature (the engine does it: `bridge.update_expected_sha256`) and returns the APK's listed hash,
     * throwing when the signature is bad. Unsigned releases are refused. [onProgress] gets 0..1, or null while the
     * size is unknown. Throws [UpdateVerificationException] (a message for people) when the check fails.
     */
    fun download(
        context: Context,
        release: Release,
        expectedSha256: (sums: ByteArray, signature: String, apkName: String) -> String,
        onProgress: (Float?) -> Unit,
    ): File {
        val sumsUrl = release.sumsUrl
        val sigUrl = release.sigUrl
        if (sumsUrl == null || sigUrl == null) {
            throw UpdateVerificationException(
                "This release is not signed, so it can't be installed automatically. Download it from the release page instead.",
            )
        }
        val expected = try {
            expectedSha256(fetchBytes(sumsUrl), String(fetchBytes(sigUrl), Charsets.US_ASCII), release.apkName)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw UpdateVerificationException(e.message ?: "The release's signature didn't check out.")
        }.lowercase()
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, APK_NAME)
        val part = File(dir, "$APK_NAME.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = open(release.apkUrl, "application/octet-stream")
        try {
            if (conn.responseCode !in 200..299) throw IOException("Download answered ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var read = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        read += n
                        onProgress(if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                }
            }
            if (total > 0 && read != total) throw IOException("Download was incomplete")
            if (hex(digest.digest()) != expected) {
                throw UpdateVerificationException(
                    "The downloaded update doesn't match the signed release, so it was deleted.",
                )
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("Couldn't save the update")
            return target
        } finally {
            conn.disconnect()
            part.delete()  // only left behind when the download failed or didn't match
        }
    }

    private fun fetchBytes(url: String): ByteArray {
        val conn = open(url, "application/octet-stream")
        try {
            if (conn.responseCode !in 200..299) throw IOException("Download answered ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** True when the app may ask Android to install an APK (always true before Android 8). */
    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** The system page where the user lets SquigMatch install apps. */
    fun unknownSourcesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Hands the downloaded APK to the system installer. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun open(url: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SquigMatch-updater")
            setRequestProperty("Accept", accept)
        }
}

/** The update could not be shown to come from a SquigMatch release: it is never installed. */
class UpdateVerificationException(message: String) : Exception(message)
