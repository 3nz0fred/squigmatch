package app.squigmatch.android.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Decodes the user's audio file to interleaved stereo float at [AB_FS] (audio.AudioEngine.load_file). */
object AudioFileDecoder {

    /** Longest stretch kept (the rest is dropped): 3 minutes of stereo float is about 69 MB. */
    const val MAX_SECONDS = 180

    class Decoded(val frames: FloatArray, val name: String)

    /** Blocking: call from a background thread. Throws with a message fit to show the user. */
    fun decode(context: Context, uri: Uri): Decoded {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("That file has no audio.")
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            var rate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            codec = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(inFormat, null, null, 0)
            codec.start()

            var out = FloatArray(1 shl 20)       // interleaved stereo, grows
            var n = 0                            // floats used
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idle = 0
            while (!outputDone) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o >= 0 -> {
                        idle = 0
                        val buf = codec.getOutputBuffer(o)!!
                        buf.order(ByteOrder.nativeOrder())
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val samples = if (pcmFloat) info.size / 4 else info.size / 2
                        val frames = samples / channels
                        if (n + frames * 2 > out.size) out = out.copyOf(maxOf(out.size * 2, n + frames * 2))
                        val fb = if (pcmFloat) buf.asFloatBuffer() else null
                        val sb = if (pcmFloat) null else buf.asShortBuffer()
                        for (f in 0 until frames) {
                            // mono is duplicated, more than two channels keep the first two (as the PC app does)
                            var l = 0f; var r = 0f
                            for (c in 0 until channels) {
                                val v = if (fb != null) fb.get() else sb!!.get() / 32768f
                                if (c == 0) l = v
                                if (c == 1) r = v
                            }
                            if (channels == 1) r = l
                            out[n++] = l; out[n++] = r
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (n / 2 >= rate.toLong() * MAX_SECONDS) outputDone = true
                    }
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (inputDone && ++idle > 300) outputDone = true
                }
            }
            if (n == 0) throw IllegalArgumentException("The audio file is empty.")
            val pcm = out.copyOf(n)
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "your file"
            return Decoded(AbDsp.resample(pcm, rate, AB_FS), name)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}
