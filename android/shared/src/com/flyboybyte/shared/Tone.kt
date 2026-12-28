package com.flyboybyte.shared

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** The pitch pipe's sound: a soft reed tone that loops with no click. */
object Tone {
    const val RATE = 44100
    const val A4 = 440.0

    /** Note names, as a pitch pipe prints them. */
    val NAMES = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
    fun name(midi: Int) = NAMES[Math.floorMod(midi, 12)]

    fun hz(midi: Double, a4: Double = A4) = a4 * 2.0.pow((midi - 69) / 12)

    private val REED = doubleArrayOf(1.0, 0.35, 0.16, 0.06, 0.02)

    /** A whole number of cycles, mostly the note itself, with just enough overtones to sound like a reed. */
    fun loop(rate: Int, midi: Int, a4: Double = A4): FloatArray {
        val hz = hz(midi.toDouble(), a4)
        val cycles = max(1, hz.roundToInt())
        val n = (cycles * rate / hz).roundToInt()
        val out = FloatArray(n) { i ->
            val p = 2 * Math.PI * cycles * i / n
            var v = 0.0
            for (h in REED.indices) v += REED[h] * sin((h + 1) * p)
            v.toFloat()
        }
        var peak = 0f
        for (v in out) peak = max(peak, abs(v))
        for (i in out.indices) out[i] *= 0.65f / peak
        return out
    }

    fun toShort(x: FloatArray) = ShortArray(x.size) { (x[it] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort() }
}
