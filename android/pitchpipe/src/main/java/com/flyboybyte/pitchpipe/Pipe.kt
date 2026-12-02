package com.flyboybyte.pitchpipe

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.VolumeShaper
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.flyboybyte.shared.Tone

/** The sound. One note at a time, starts within a few milliseconds of the touch and fades out with no click. */
class Pipe {
    private val main = Handler(Looper.getMainLooper())
    private val loops = HashMap<Int, ShortArray>()
    private var tuning = Tone.A4
    private var current: Pair<AudioTrack, VolumeShaper>? = null

    /** The note sounding now, or -1. */
    var now = -1
        private set

    /** Set when the phone would not make sound, so the screen can say so once. */
    var failed = false
        private set

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val format = AudioFormat.Builder()
        .setSampleRate(Tone.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()

    @Synchronized
    private fun loop(midi: Int) = loops.getOrPut(midi) { Tone.toShort(Tone.loop(Tone.RATE, midi, tuning)) }

    /** Gets the notes ready before they are needed. Call from a background thread. */
    fun warm(low: Int, a4: Double) {
        setTuning(a4)
        for (m in low until low + 13) loop(m)
    }

    @Synchronized
    fun setTuning(a4: Double) {
        if (a4 != tuning) {
            tuning = a4
            loops.clear()
        }
    }

    fun start(midi: Int) {
        stop()
        now = midi
        try {
            val data = loop(midi)
            val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                .setBufferSizeInBytes(data.size * 2).setTransferMode(AudioTrack.MODE_STATIC)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
            track.write(data, 0, data.size)
            track.setLoopPoints(0, data.size, -1)
            val fade = track.createVolumeShaper(
                VolumeShaper.Configuration.Builder().setDuration(30).setCurve(floatArrayOf(0f, 1f), floatArrayOf(0f, 1f)).build(),
            )
            track.play()
            fade.apply(VolumeShaper.Operation.PLAY)
            current = track to fade
        } catch (e: Exception) {
            Log.w("Pipe", "no sound", e)
            failed = true
        }
    }

    fun stop() {
        now = -1
        val (track, fade) = current ?: return
        current = null
        try {
            fade.apply(VolumeShaper.Operation.REVERSE)
        } catch (e: Exception) {
            Log.w("Pipe", "fade", e)
        }
        main.postDelayed({ runCatching { track.release() } }, 150)
    }
}
