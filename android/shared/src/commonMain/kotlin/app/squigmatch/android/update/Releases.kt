package app.squigmatch.android.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// The parts of GitHub's releases list the updater reads, and the choice of which release to offer.
// Pure Kotlin (no Android imports) so the rules can be unit tested on the JVM.

const val CHANNEL_STABLE = "stable"
const val CHANNEL_BETA = "beta"

@Serializable
data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    val size: Long = 0,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

/**
 * A release the app can install: its version, the APK to download and the signed file list (SHA256SUMS and its
 * Ed25519 signature) that the download is checked against. [sumsUrl]/[sigUrl] are null for releases made before
 * signing began; those are never installed automatically.
 */
data class Release(
    val version: String,
    val parsed: Version,
    val prerelease: Boolean,
    val pageUrl: String,
    val apkUrl: String,
    val apkSize: Long,
    val apkName: String = "SquigMatch.apk",
    val sumsUrl: String? = null,
    val sigUrl: String? = null,
)

const val SUMS_NAME = "SHA256SUMS"
const val SIG_NAME = "SHA256SUMS.sig"

/** What the Settings screen shows about the update check. */
sealed interface UpdateCheck {
    data object Idle : UpdateCheck
    data object Checking : UpdateCheck
    data class Current(val installed: String) : UpdateCheck
    data class Available(val release: Release) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

private val json = Json { ignoreUnknownKeys = true }

fun parseReleases(text: String): List<GitHubRelease> = json.decodeFromString<List<GitHubRelease>>(text)

/** A GitHub release as an installable [Release], or null when it is a draft, has no version or has no APK. */
fun toRelease(r: GitHubRelease): Release? {
    if (r.draft) return null
    val version = r.tagName.trim().removePrefix("v").removePrefix("V")
    val parsed = Version.parse(version) ?: return null
    val apk = r.assets.firstOrNull { it.name.equals("SquigMatch.apk", ignoreCase = true) }
        ?: r.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
        ?: return null
    return Release(
        version = version, parsed = parsed, prerelease = r.prerelease || parsed.pre.isNotEmpty(),
        pageUrl = r.htmlUrl, apkUrl = apk.downloadUrl, apkSize = apk.size, apkName = apk.name,
        sumsUrl = r.assets.firstOrNull { it.name == SUMS_NAME }?.downloadUrl?.ifEmpty { null },
        sigUrl = r.assets.firstOrNull { it.name == SIG_NAME }?.downloadUrl?.ifEmpty { null },
    )
}

/** The newest release for [channel]: stable ignores pre-releases, beta takes the newest of any kind. */
fun pickRelease(releases: List<GitHubRelease>, channel: String): Release? {
    val candidates = releases.mapNotNull(::toRelease)
    val pool = if (channel == CHANNEL_BETA) candidates else candidates.filterNot { it.prerelease }
    return pool.maxByOrNull { it.parsed }
}

/** True when [release] is a newer version than the installed one. Unreadable versions are never offered. */
fun isNewer(release: Release, installed: String): Boolean {
    val current = Version.parse(installed) ?: return false
    return release.parsed > current
}

/** Lower-case hex, as sha256sum writes it. */
fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
