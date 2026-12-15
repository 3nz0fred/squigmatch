package app.squigmatch.android.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

/**
 * Plays digital silence to the phone's Bluetooth audio output while the EQ is read or written. The FiiO Retro Nano's
 * DSP only answers EQ commands (status 06, "incorrect state", otherwise) while an audio stream is running.
 *
 * It is a plain [AudioTrack] (media usage, 48 kHz stereo PCM16 zeros, streaming mode) fed by a writer thread. It never
 * asks for audio focus, so the user's music keeps playing untouched: zeros mixed into a stream change nothing, and
 * requesting focus (even a transient one) would pause or duck other apps. When Android knows which output is the
 * device ([bluetoothAddress]), the track is pinned to it so the silence can't land on the phone's speaker.
 *
 * [start] begins streaming at once; [awaitLeadIn] then waits out whatever is left of the lead-in (A2DP needs about a
 * second to start), so the first command goes out while audio is flowing, and the connect time counts towards it.
 * [stop] and [close] are thread-safe and idempotent.
 */
class SilencePlayer(private val context: Context, private val bluetoothAddress: String? = null) : AutoCloseable {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var feeder: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var running = false
    @Volatile private var startedAt = 0L

    fun start() {
        synchronized(lock) {
            if (track != null) return
            acquireWakeLock()
            try {
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val size = maxOf(min, CHUNK * 4)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                    )
                    .setAudioFormat(format).setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
                outputFor(bluetoothAddress)?.let { t.setPreferredDevice(it) }
                track = t
                running = true
                startedAt = System.nanoTime()
                t.play()
                feeder = thread(name = "bt-silence", isDaemon = true) {
                    val zeros = ByteArray(CHUNK)
                    try {
                        while (running) if (t.write(zeros, 0, zeros.size) < 0) break   // blocks until the buffer has room
                    } catch (_: Exception) {
                    }
                }
            } catch (t: Throwable) {
                running = false
                track?.let { runCatching { it.release() } }
                track = null
                feeder = null
                releaseWakeLock()
                throw t
            }
        }
    }

    /** Sleeps until [leadInMs] have passed since [start], returning early if stopped. */
    fun awaitLeadIn(leadInMs: Long = LEAD_IN_MS) {
        if (!running) return
        val left = leadInMs - (System.nanoTime() - startedAt) / 1_000_000L
        if (left > 0) Thread.sleep(left)
    }

    fun stop() {
        val t: AudioTrack?
        val f: Thread?
        synchronized(lock) {
            running = false
            t = track
            f = feeder
            track = null
            feeder = null
            releaseWakeLock()
        }
        if (t != null) {
            runCatching { t.pause(); t.flush() }
            runCatching { f?.join(JOIN_MS) }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }

    override fun close() = stop()

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val granted = try {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WAKE_LOCK) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
        if (!granted) return
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (_: SecurityException) {
            wakeLock = null
        } catch (_: Exception) {
            wakeLock = null
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        wakeLock = null
        try {
            if (wl.isHeld) wl.release()
        } catch (_: Exception) {
        }
    }

    private fun outputFor(address: String?): AudioDeviceInfo? {
        if (address == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null   // AudioDeviceInfo.address is API 28
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(address, ignoreCase = true)
        }
    }

    companion object {
        const val RATE = 48_000
        /** About 100 ms of stereo PCM16. */
        private const val CHUNK = RATE / 10 * 4
        /** Time for A2DP to start streaming before the first command (the link is usually up after about a second). */
        const val LEAD_IN_MS = 1200L
        private const val JOIN_MS = 500L
        private const val WAKE_LOCK_TAG = "SquigMatch:BtSilence"
        /** Safety cap so a forgotten SilencePlayer can never hold the CPU awake indefinitely. */
        private const val WAKE_LOCK_TIMEOUT_MS = 120_000L
    }
}
