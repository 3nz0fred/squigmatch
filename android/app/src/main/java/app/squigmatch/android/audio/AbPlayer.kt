package app.squigmatch.android.audio

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.squigmatch.android.eq.EqBand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow

/** What the source picker offers: the four test signals (audio.SOURCES) and the user's own file. */
enum class AbChoice(val label: String) {
    Pink("Pink noise"), Bass("Bass transients"), Pad("Harmonic pad"), Sweep("Log sine sweep"), File("Your audio file");

    val signal: AbDsp.Signal? get() = when (this) {
        Pink -> AbDsp.Signal.PINK; Bass -> AbDsp.Signal.BASS; Pad -> AbDsp.Signal.PAD; Sweep -> AbDsp.Signal.SWEEP
        File -> null
    }
}

/** What the UI shows. [owner] is the key of the card that is playing (or last played), so only that card shows Stop. */
data class AbUi(
    val playing: Boolean = false,
    val owner: String? = null,
    val choice: AbChoice = AbChoice.Pink,
    val mode: AbMode = AbMode.Eq,
    val loudnessMatch: Boolean = true,
    val levelDb: Float = -12f,
    val fileName: String? = null,
    /** Generating a signal, decoding a file or working out the loudness match. */
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * The one shared A/B player (audio.AudioEngine on Windows): a single AudioTrack on its own thread, so two cards
 * never play at once; starting from a second card takes over. EQ changes are published live through
 * [updateEq]. Call every function from the main thread.
 */
object AbPlayer {
    private val _ui = MutableStateFlow(AbUi())
    val ui: StateFlow<AbUi> = _ui.asStateFlow()

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ab-prepare").apply { isDaemon = true } }
    private val queued = AtomicBoolean(false)
    private val lock = Any()

    // inputs, written on the main thread, read by the worker
    @Volatile private var bands: List<EqBand> = emptyList()
    @Volatile private var preampDb: Double = 0.0
    private val sources = HashMap<AbChoice, AbSource>()   // worker only, except [file]
    @Volatile private var file: AbSource? = null

    private class Session(
        val mixer: AbMixer,
        val track: AudioTrack,
        val audioManager: AudioManager,
        var focus: AudioFocusRequest?,
        val noisy: BroadcastReceiver,
        val appContext: Context,
    ) {
        var focusListener: AudioManager.OnAudioFocusChangeListener? = null
        @Volatile var thread: Thread? = null
    }

    private var session: Session? = null
    private var hooked = false

    // ---------------------------------------------------------------- controls

    /** Start (or take over) playing [eq] for the card with key [owner]. */
    fun play(context: Context, owner: String, eq: List<EqBand>, preamp: Double) {
        val app = context.applicationContext
        hookApp(app)
        bands = eq; preampDb = preamp
        stopNow()                                    // a take-over: the old session ramps down on its own
        try {
            val s = startSession(app)
            synchronized(lock) { session = s }
            _ui.update { it.copy(playing = true, owner = owner, error = null) }
            publish()
        } catch (e: Exception) {
            _ui.update { it.copy(playing = false, owner = owner, error = e.message ?: "Could not start audio.") }
        }
    }

    /** Fades out and stops. Safe when nothing plays. */
    fun stop() {
        stopNow()
        _ui.update { it.copy(playing = false) }
    }

    fun stopIfOwner(owner: String) { if (_ui.value.owner == owner && _ui.value.playing) stop() }

    /** The EQ changed (a band was dragged): only the card that is playing may change what is heard. */
    fun updateEq(owner: String, eq: List<EqBand>, preamp: Double) {
        if (_ui.value.owner != owner) return
        bands = eq; preampDb = preamp
        if (_ui.value.playing) publish()
    }

    fun setMode(m: AbMode) { _ui.update { it.copy(mode = m) }; publish() }
    fun setLoudnessMatch(on: Boolean) { _ui.update { it.copy(loudnessMatch = on) }; publish() }
    fun setLevelDb(db: Float) {
        _ui.update { it.copy(levelDb = db) }
        synchronized(lock) { session?.mixer?.level = 10.0.pow(db / 20.0) }
    }

    /** Switches test signal; "Your audio file" without a file asks the card to open the picker (it checks [AbUi.fileName]). */
    fun setChoice(c: AbChoice) { _ui.update { it.copy(choice = c, error = null) }; publish() }

    /** Decodes [uri] on a background thread and makes it the source. */
    fun loadFile(context: Context, uri: Uri) {
        val app = context.applicationContext
        _ui.update { it.copy(busy = true, error = null) }
        worker.execute {
            try {
                val d = AudioFileDecoder.decode(app, uri)
                file = AbSource("file", d.frames)
                _ui.update { it.copy(choice = AbChoice.File, fileName = d.name) }
            } catch (e: Throwable) {
                _ui.update { it.copy(error = e.message ?: "Could not read that file.") }
            }
            _ui.update { it.copy(busy = false) }
            publishNow()
        }
    }

    // ---------------------------------------------------------------- state building (off the main thread)

    private fun publish() {
        if (queued.compareAndSet(false, true)) worker.execute { queued.set(false); publishNow() }
    }

    private fun publishNow() {
        val s = synchronized(lock) { session } ?: return
        val ui = _ui.value
        try {
            val src = sourceFor(ui.choice)
            if (src == null) {
                _ui.update { it.copy(busy = false) }
                return
            }
            _ui.update { it.copy(busy = true) }
            val st = AbState.build(bands, preampDb, src, ui.mode, ui.loudnessMatch)
            s.mixer.state = st
        } catch (e: Throwable) {
            _ui.update { it.copy(error = e.message ?: "Audio failed.") }
        } finally {
            _ui.update { it.copy(busy = false) }
        }
    }

    private fun sourceFor(c: AbChoice): AbSource? {
        val sig = c.signal ?: return file
        return sources.getOrPut(c) { AbSource(c.name, AbDsp.generate(sig)) }
    }

    // ---------------------------------------------------------------- the audio session

    private fun startSession(app: Context): Session {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(AB_FS)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val minBytes = AudioTrack.getMinBufferSize(AB_FS, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs).setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBytes, BLOCK * 2 * 4 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= 26) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        val track = builder.build()

        val mixer = AbMixer().also { it.level = 10.0.pow(_ui.value.levelDb / 20.0) }
        val noisy = object : BroadcastReceiver() {          // headphones unplugged: do not blast the speaker
            override fun onReceive(c: Context?, i: Intent?) { stop() }
        }
        val s = Session(mixer, track, am, null, noisy, app)

        val onFocus = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { stop() }
            }
        }
        s.focusListener = onFocus
        val granted = if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(onFocus).build()
            s.focus = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(onFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            track.release()
            throw IllegalStateException("Another app is using the audio.")
        }
        app.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        track.play()
        val t = Thread({
            val buf = FloatArray(BLOCK * 2)
            var drained = 0
            try {
                while (true) {
                    mixer.render(buf, BLOCK)
                    val w = track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
                    if (w < 0) break
                    if (mixer.stopping) { if (mixer.silent || ++drained > 40) break }   // ~0.9 s at most
                }
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        }, "ab-audio").apply { priority = Thread.MAX_PRIORITY; isDaemon = true }
        s.thread = t
        t.start()
        return s
    }

    private fun stopNow() {
        val s = synchronized(lock) { val x = session; session = null; x } ?: return
        s.mixer.stopping = true                 // the thread ramps to silence, then stops and releases the track
        runCatching { s.appContext.unregisterReceiver(s.noisy) }
        if (Build.VERSION.SDK_INT >= 26) s.focus?.let { s.audioManager.abandonAudioFocusRequest(it) }
        else @Suppress("DEPRECATION") s.audioManager.abandonAudioFocus(s.focusListener)
    }

    /** Stop when the app goes to the background (once per process). */
    private fun hookApp(app: Context) {
        if (hooked) return
        hooked = true
        (app as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(activity: Activity) { if (!activity.isChangingConfigurations) stop() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private const val BLOCK = 1024
}
