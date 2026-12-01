package com.flyboybyte.voicestudio

import kotlin.math.max
import kotlin.math.min

/**
 * Renders a song block by block into interleaved stereo. Playback and export both use it, so what
 * you hear is what you get. Volume, pan, offset and audio can be changed while it runs.
 */
class Mixer(
    private val rate: Int,
    val voices: List<Voice>,
    /** First song frame to play (may be negative during a pre-roll). */
    start: Int,
    /** Loop region in frames, or null. */
    private val loopStart: Int = 0,
    private val loopEnd: Int = 0,
    /** A bar of metronome that follows song time, or null. */
    private val metronome: FloatArray? = null,
    /** Frames of lead-in before the song starts, used for the count-in. */
    val leadFrames: Int = 0,
    /** Clicks placed in the lead-in. */
    private val countClicks: List<Pair<Int, FloatArray>> = emptyList(),
) {
    class Voice(
        @Volatile var data: ShortArray,
        @Volatile var gain: Float,
        @Volatile var pan: Float,
        /** Frames this voice starts after the song does (negative = before). */
        @Volatile var offset: Int,
    ) {
        internal var left = Float.NaN
        internal var right = Float.NaN
        internal var send = Float.NaN
    }

    @Volatile var reverb = 0f

    private val looping = loopEnd > loopStart
    val startFrame = if (looping && (start < loopStart || start >= loopEnd)) loopStart else start
    private var position = startFrame
    private var lead = 0
    private val roomLeft = Reverb(rate, 0)
    private val roomRight = Reverb(rate, 23)
    private var send = FloatArray(0)
    private var wetLeft = FloatArray(0)
    private var wetRight = FloatArray(0)

    /** Song frame just past the last voice. */
    val end: Int get() = voices.maxOfOrNull { it.data.size + it.offset } ?: 0

    /** True once everything, including the reverb tail, has been rendered. */
    val finished: Boolean get() = !looping && position >= end + if (reverb > 0) (rate * 1.2).toInt() else 0

    /** Song frame heard after [played] output frames. */
    fun songFrame(played: Long): Int {
        val p = startFrame + max(0L, played - leadFrames)
        return if (looping && p >= loopEnd) (loopStart + (p - loopStart) % (loopEnd - loopStart)).toInt() else p.toInt()
    }

    /** Fills [frames] stereo frames of [out]. */
    fun render(out: FloatArray, frames: Int) {
        if (send.size < frames) {
            send = FloatArray(frames)
            wetLeft = FloatArray(frames)
            wetRight = FloatArray(frames)
        }
        out.fill(0f, 0, frames * 2)
        send.fill(0f, 0, frames)
        // block gains glide to their targets so changes do not click
        val targets = voices.map { v -> Triple(v.gain * Dsp.panLeft(v.pan), v.gain * Dsp.panRight(v.pan), v.gain) }
        voices.forEachIndexed { n, v ->
            if (v.left.isNaN()) { v.left = targets[n].first; v.right = targets[n].second; v.send = targets[n].third }
        }
        val clicks = FloatArray(frames)
        var done = 0
        while (done < frames) {
            if (lead < leadFrames) {
                val n = min(frames - done, leadFrames - lead)
                for ((at, sound) in countClicks) {
                    for (i in max(0, at - lead) until min(n, at + sound.size - lead)) clicks[done + i] += sound[lead + i - at]
                }
                lead += n
                done += n
                continue
            }
            val n = if (looping) min(frames - done, loopEnd - position) else frames - done
            voices.forEachIndexed { index, v ->
                val data = v.data
                val first = position - v.offset
                val (toLeft, toRight, toSend) = targets[index]
                for (i in max(0, -first) until min(n, data.size - first)) {
                    val t = (done + i + 1).toFloat() / frames
                    val s = Dsp.toFloatSample(data[first + i])
                    val j = done + i
                    out[j * 2] += s * (v.left + (toLeft - v.left) * t)
                    out[j * 2 + 1] += s * (v.right + (toRight - v.right) * t)
                    send[j] += s * (v.send + (toSend - v.send) * t)
                }
            }
            val bar = metronome
            if (bar != null) {
                for (i in 0 until n) clicks[done + i] += bar[Math.floorMod(position + i, bar.size)]
            }
            position += n
            done += n
            if (looping && position >= loopEnd) position = loopStart
        }
        voices.forEachIndexed { n, v -> v.left = targets[n].first; v.right = targets[n].second; v.send = targets[n].third }
        val wet = reverb * Dsp.REVERB_WET
        if (wet > 0) {
            roomLeft.process(send, wetLeft, frames)
            roomRight.process(send, wetRight, frames)
        }
        for (i in 0 until frames) {
            var l = out[i * 2]
            var r = out[i * 2 + 1]
            if (wet > 0) { l += wetLeft[i] * wet; r += wetRight[i] * wet }
            // clicks skip the master level and the room
            out[i * 2] = Dsp.softClip(l * Dsp.MASTER + clicks[i])
            out[i * 2 + 1] = Dsp.softClip(r * Dsp.MASTER + clicks[i])
        }
    }
}
