package app.darkslide.ruler

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * The click on the notch (spec 4.3): 12 ms of fading noise through a 2 kHz band-pass at −30 dB. Made once, kept in a
 * static track of the platform's mixer. It is a sound of the interface: it follows the system's volume and is silent when
 * the phone is. Everything runs on its own thread, so that a drag never waits for the mixer.
 */
internal object Click {
    private val thread by lazy { Executors.newSingleThreadExecutor { Thread(it, "click").apply { isDaemon = true } } }
    private var track: AudioTrack? = null

    /** The setting is on: the first click must not be late. */
    fun ready() = run { track = track ?: make() }

    fun play() = run {
        val t = track ?: make().also { track = it }
        if (t.playState != AudioTrack.PLAYSTATE_STOPPED) t.stop()       // it stays "playing" after its last sample
        t.reloadStaticData()
        t.play()
    }

    fun release() = run { track?.release(); track = null }

    private fun run(what: () -> Unit) {
        thread.execute {
            try { what() } catch (e: Exception) {                       // no sound here; the next click tries anew
                Log.w("darkslide", "the click failed", e)
                try { track?.release() } catch (_: Exception) {}
                track = null
            }
        }
    }

    private fun make(): AudioTrack {
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_SYSTEM).takeIf { it in 8000..192000 } ?: 48000
        val pcm = samples(rate)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        t.write(pcm, 0, pcm.size)
        return t
    }

    /** The mockup's sound: white noise fading to nothing in 12 ms, a band-pass at 2 kHz with Q 1.4 (0 dB at its middle), −30 dB; 4 ms for the filter to ring out. */
    fun samples(rate: Int): ShortArray {
        val n = (rate * .012).roundToInt()
        val w = 2 * PI * 2000 / rate
        val alpha = sin(w) / (2 * 1.4)
        val a0 = 1 + alpha
        val b = alpha / a0
        val a1 = -2 * cos(w) / a0
        val a2 = (1 - alpha) / a0
        val gain = 10.0.pow(-30 / 20.0)
        val noise = Random(2)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        return ShortArray(n + (rate * .004).roundToInt()) { i ->
            val x = if (i < n) (noise.nextDouble() * 2 - 1) * (1 - i.toDouble() / n) else 0.0
            val y = b * (x - x2) - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            (y * gain * 32767).roundToInt().toShort()
        }
    }
}
