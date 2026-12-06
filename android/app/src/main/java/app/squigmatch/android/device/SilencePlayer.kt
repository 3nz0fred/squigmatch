package app.squigmatch.android.device

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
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
 * [stop] releases the track.
 */
class SilencePlayer(private val context: Context, private val bluetoothAddress: String? = null) : AutoCloseable {
    private var track: AudioTrack? = null
    private var feeder: Thread? = null
    @Volatile private var running = false
    private var startedAt = 0L

    fun start() {
        if (track != null) return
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
    }

    /** Sleeps until [leadInMs] have passed since [start]. */
    fun awaitLeadIn(leadInMs: Long = LEAD_IN_MS) {
        val left = leadInMs - (System.nanoTime() - startedAt) / 1_000_000L
        if (left > 0) Thread.sleep(left)
    }

    fun stop() {
        running = false
        val t = track ?: return
        track = null
        runCatching { t.pause(); t.flush() }
        runCatching { feeder?.join(JOIN_MS) }
        runCatching { t.stop() }
        runCatching { t.release() }
        feeder = null
    }

    override fun close() = stop()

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
    }
}
