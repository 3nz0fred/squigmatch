package app.squigmatch.android.update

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
     * Downloads the release's APK to cacheDir/updates/SquigMatch.apk. [onProgress] gets 0..1, or null
     * while the size is unknown.
     */
    fun download(context: Context, release: Release, onProgress: (Float?) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, APK_NAME)
        val part = File(dir, "$APK_NAME.part")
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
                        read += n
                        onProgress(if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                }
            }
            if (total > 0 && read != total) throw IOException("Download was incomplete")
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("Couldn't save the update")
            return target
        } finally {
            conn.disconnect()
            part.delete()  // only left behind when the download failed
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
