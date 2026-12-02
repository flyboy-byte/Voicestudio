package com.flyboybyte.voicestudio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.VolumeShaper
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val RATE = 48000
private const val BLOCK = 960 // 20 ms

/** Playback, recording, sync and the pitch pipe. Knows nothing about the screen. */
class AudioEngine(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("audio", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    /** Called when another app takes the audio over. */
    var onInterrupted: () -> Unit = {}

    // ---------- Devices ----------
    var micId = prefs.getInt("mic", 0)
        set(value) { field = value; prefs.edit().putInt("mic", value).apply() }
    var outputId = prefs.getInt("out", 0)
        set(value) { field = value; prefs.edit().putInt("out", value).apply() }

    fun devices(inputs: Boolean): List<AudioDeviceInfo> = manager.getDevices(if (inputs) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY && it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX }

    private fun device(inputs: Boolean, id: Int) = if (id == 0) null else devices(inputs).firstOrNull { it.id == id }

    private val headphoneTypes = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        26 /* BLE headset, API 31 */,
    )

    fun headphonesConnected() = devices(false).any { it.type in headphoneTypes }

    // ---------- Sync ----------
    // Extra delay on top of what the device's timestamps report, remembered per kind of output.
    private fun syncKey(): String {
        val out = device(false, outputId) ?: devices(false).firstOrNull { it.type in headphoneTypes }
        return "sync." + (out?.type ?: 0) + "." + (out?.productName ?: "")
    }

    var syncMs: Int
        get() = prefs.getInt(syncKey(), 0)
        set(value) { prefs.edit().putInt(syncKey(), value).apply() }
    val syncMeasured: Boolean get() = prefs.contains(syncKey())
    fun clearSync() { prefs.edit().remove(syncKey()).apply() }

    // ---------- Audio focus ----------
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change -> if (change < 0 && change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) onInterrupted() }, main)
        .build()

    // ---------- Playback ----------
    private class Player(
        val mixer: Mixer,
        private val track: AudioTrack,
        private val endless: Boolean,
        private val onFinished: (Player) -> Unit,
    ) : Thread("playback") {
        @Volatile private var stopping = false
        @Volatile var stamp: Dsp.Stamp? = null
        @Volatile var written = 0L
        private var released = false

        override fun run() {
            priority = MAX_PRIORITY
            val buffer = FloatArray(BLOCK * 2)
            val time = AudioTimestamp()
            track.play()
            while (!stopping && (endless || !mixer.finished)) {
                mixer.render(buffer, BLOCK)
                var offset = 0
                while (offset < buffer.size && !stopping) {
                    val n = track.write(buffer, offset, buffer.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) { if (n < 0) stopping = true; break }
                    offset += n
                }
                written += offset / 2
                if (track.getTimestamp(time) && time.framePosition > 0) stamp = Dsp.Stamp(time.framePosition, time.nanoTime)
            }
            val ranOut = !stopping
            if (ranOut) {
                // let what is queued reach the speaker
                track.stop()
                var waited = 0
                while (!stopping && waited < 1500 && (track.playbackHeadPosition.toLong() and 0xffffffffL) < written) { sleep(20); waited += 20 }
            }
            synchronized(this) { released = true; track.release() }
            if (ranOut) onFinished(this)
        }

        /** Output frames that have actually been heard. */
        fun heard(): Long = synchronized(this) {
            val s = stamp
            val value = if (s != null) s.frame + (System.nanoTime() - s.nanos) * RATE / 1_000_000_000L
            else if (released) written else track.playbackHeadPosition.toLong() and 0xffffffffL
            value.coerceIn(0, written)
        }

        fun finish() {
            stopping = true
            synchronized(this) { if (!released) { track.pause(); track.flush() } }
            join(1000)
        }
    }

    @Volatile private var player: Player? = null

    private fun newTrack(): AudioTrack {
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val smallest = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setBufferSizeInBytes(max(smallest * 2, BLOCK * 8 * 3)).setTransferMode(AudioTrack.MODE_STREAM).build()
        device(false, outputId)?.let { track.preferredDevice = it }
        return track
    }

    fun play(mixer: Mixer, endless: Boolean = false, onFinished: () -> Unit = {}) {
        stop()
        manager.requestAudioFocus(focus)
        player = Player(mixer, newTrack(), endless) { done -> main.post { if (player === done) { player = null; onFinished() } } }.also { it.start() }
    }

    fun stop() {
        player?.finish()
        player = null
    }

    val activeMixer: Mixer? get() = player?.mixer
    fun heardFrames(): Long = player?.heard() ?: 0

    // ---------- Capture ----------
    private class Capture(private val record: AudioRecord) : Thread("capture") {
        @Volatile private var stopping = false
        @Volatile var count = 0L
        @Volatile var stamp: Dsp.Stamp? = null
        @Volatile var level = 0f
        private val chunks = ArrayList<ShortArray>()
        private val recent = ShortArray(4096)
        private var recentCount = 0

        override fun run() {
            priority = MAX_PRIORITY
            val buffer = ShortArray(BLOCK)
            val time = AudioTimestamp()
            record.startRecording()
            while (!stopping) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) { if (n < 0) break else continue }
                if (count < RATE * 620L) chunks.add(buffer.copyOf(n))
                count += n
                var peak = 0
                for (i in 0 until n) peak = max(peak, abs(buffer[i].toInt()))
                level = max(peak / 32768f, level * 0.85f)
                synchronized(recent) {
                    recent.copyInto(recent, 0, n, recent.size)
                    buffer.copyInto(recent, recent.size - n, 0, n)
                    recentCount = min(recent.size, recentCount + n)
                }
                if (record.getTimestamp(time, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && time.framePosition > 0) {
                    stamp = Dsp.Stamp(time.framePosition, time.nanoTime)
                }
            }
            record.stop()
            record.release()
        }

        fun pitch(): Double {
            val copy = synchronized(recent) { if (recentCount < recent.size) return 0.0 else recent.copyOf() }
            return Dsp.detectPitch(copy, copy.size, RATE)
        }

        fun finish(): ShortArray {
            stopping = true
            join(1500)
            val all = ShortArray(chunks.sumOf { it.size })
            var at = 0
            for (c in chunks) { c.copyInto(all, at); at += c.size }
            chunks.clear()
            return all
        }
    }

    @SuppressLint("MissingPermission") // the activity asks before calling
    private fun newCapture(): Capture {
        // By Android's rules this source has no gain control or noise suppression, at a usable level.
        // (UNPROCESSED is much quieter on many phones.)
        val source = MediaRecorder.AudioSource.VOICE_RECOGNITION
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val smallest = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(max(smallest * 4, RATE)).build()
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); error("Microphone unavailable") }
        device(true, micId)?.let { record.preferredDevice = it }
        return Capture(record)
    }

    // ---------- Recording ----------
    inner class Take(private val mixer: Mixer, private val songStart: Long) {
        private val capture = newCapture()
        private var countAtStart = 0L

        fun start() {
            capture.start()
            countAtStart = capture.count
            play(mixer, endless = true)
        }

        val level: Float get() = capture.level
        fun pitch() = capture.pitch()

        /**
         * Stops, and returns the audio from the moment that lines up with output frame [songStart],
         * shifted by [extraMs]. Starts [earlyMs] sooner if asked, for calibration. Call off the main thread.
         */
        fun finish(extraMs: Int = syncMs, earlyMs: Int = 0): ShortArray {
            Thread.sleep(250) // the last words are still on their way in
            val out = player?.takeIf { it.mixer === mixer }
            val outStamp = out?.stamp
            val inStamp = capture.stamp
            main.post { if (activeMixer === mixer) stop() }
            val all = capture.finish()
            val guess = countAtStart + songStart + RATE * 120 / 1000
            var first = if (outStamp != null && inStamp != null) Dsp.alignedInputFrame(outStamp, inStamp, songStart, RATE) else guess
            if (abs(first - guess) > RATE) first = guess // timestamps that far out are not believable
            first += (extraMs - earlyMs).toLong() * RATE / 1000
            val length = (all.size - first).coerceIn(0, RATE * 620L).toInt()
            val take = ShortArray(length)
            val skip = max(0L, -first).toInt()
            if (length > skip) all.copyInto(take, skip, (first + skip).toInt(), (first + length).toInt())
            return take
        }

        fun cancel() {
            stop()
            capture.finish()
        }
    }

    /** Opens the mic and starts the backing. Output frame [songStart] is where the new take begins. */
    fun record(backing: Mixer, songStart: Long): Take {
        val take = Take(backing, songStart)
        take.start()
        return take
    }

    /** Plays clicks and listens for them. Blocks for a few seconds; call off the main thread. */
    fun calibrate(): Int? {
        val signal = Dsp.toShort(Dsp.calibrationSignal(RATE))
        val lead = RATE / 2
        val mixer = Mixer(RATE, listOf(Mixer.Voice(signal, 1.4f, 0f, 0)), 0, leadFrames = lead)
        val take = record(mixer, lead.toLong())
        Thread.sleep(500L + signal.size * 1000L / RATE + 1200)
        val heard = take.finish(extraMs = 0, earlyMs = 250)
        val found = Dsp.findDelay(heard, RATE, 0.0, 900.0) ?: return null
        return (found.ms - 250).toInt().also { syncMs = it }
    }

    // ---------- Pitch pipe ----------
    private var tone: Pair<AudioTrack, VolumeShaper>? = null
    private var toneEnd: Runnable? = null
    private val tones = HashMap<Int, ShortArray>()

    fun playTone(midi: Int, hold: Boolean) {
        stopTone()
        val data = tones.getOrPut(midi) { Dsp.toShort(Dsp.toneLoop(RATE, midi)) }
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setBufferSizeInBytes(data.size * 2).setTransferMode(AudioTrack.MODE_STATIC)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
        track.write(data, 0, data.size)
        track.setLoopPoints(0, data.size, -1)
        device(false, outputId)?.let { track.preferredDevice = it }
        val fade = track.createVolumeShaper(
            VolumeShaper.Configuration.Builder().setDuration(40).setCurve(floatArrayOf(0f, 1f), floatArrayOf(0f, 1f)).build(),
        )
        track.play()
        fade.apply(VolumeShaper.Operation.PLAY)
        tone = track to fade
        if (!hold) toneEnd = Runnable { stopTone() }.also { main.postDelayed(it, 1800) }
    }

    fun stopTone() {
        toneEnd?.let(main::removeCallbacks)
        toneEnd = null
        val (track, fade) = tone ?: return
        tone = null
        fade.apply(VolumeShaper.Operation.REVERSE)
        main.postDelayed({ track.release() }, 200)
    }

    fun release() {
        stop()
        stopTone()
        manager.abandonAudioFocusRequest(focus)
    }
}
