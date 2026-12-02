package com.flyboybyte.voicestudio

import java.util.WeakHashMap
import kotlin.math.max

/** What the screen is showing. Touched only on the main thread. */
class Session {
    class Loop(var a: Double? = null, var b: Double? = null, var on: Boolean = false)

    /** The pitch and level sung at a moment of the take being recorded. */
    class Point(val t: Double, val midi: Double, val level: Float)

    class Recording(val take: AudioEngine.Take, val index: Int, val from: Double) {
        var pos = from
        val trace = ArrayList<Point>()
        var stopping = false
    }

    var song = Song("")
    var takes = MutableList<ShortArray?>(4) { null }
    val pitches = WeakHashMap<ShortArray, FloatArray>()
    var selected = 0
    var playhead = 0.0
    var speed = 1.0
    var loop = Loop()
    var notesView = false
    var aligning = -1
    var recording: Recording? = null

    fun duration(): Double {
        var d = 0.0
        takes.forEachIndexed { i, x -> if (x != null) d = max(d, x.size.toDouble() / RATE + song.tracks[i].nudgeMs / 1000.0) }
        return d
    }

    /** The stretch of song time on screen: start and length in seconds. */
    fun span(): Pair<Double, Double> {
        if (aligning >= 0) return max(-1.0, playhead - 2) to 4.0
        var d = max(duration(), 8.0)
        recording?.let { d = max(d, it.pos + 4) }
        return 0.0 to d
    }

    fun noteAt(i: Int, t: Double): Double {
        val take = takes[i] ?: return 0.0
        val p = pitches[take] ?: return 0.0
        val k = Math.round((t - song.tracks[i].nudgeMs / 1000.0) / Dsp.PITCH_HOP_S).toInt()
        return if (k >= 0 && k < p.size) p[k].toDouble() else 0.0
    }
}

fun formatTime(seconds: Double): String {
    val tenths = (max(0.0, seconds) * 10).toLong()
    return "%d:%02d.%d".format(java.util.Locale.ROOT, tenths / 600, tenths / 10 % 60, tenths % 10)
}
