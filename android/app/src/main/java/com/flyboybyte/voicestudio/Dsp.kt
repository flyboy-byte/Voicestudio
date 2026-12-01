package com.flyboybyte.voicestudio

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure audio maths with no Android imports, so it runs in unit tests. Mirrors dsp.js: keep the two in step.
 * Takes are kept as 16-bit mono (ShortArray) to save memory.
 */
object Dsp {
    const val MASTER = 0.8f
    const val REVERB_WET = 0.35f
    const val PITCH_HOP_S = 0.025

    // ---------- Sample formats ----------
    fun toShortSample(v: Float): Short {
        val s = v.coerceIn(-1f, 1f)
        return (if (s < 0) s * 32768f else s * 32767f).roundToInt().toShort()
    }

    fun toFloatSample(v: Short): Float = if (v < 0) v / 32768f else v / 32767f
    fun toShort(x: FloatArray) = ShortArray(x.size) { toShortSample(x[it]) }
    fun toFloat(x: ShortArray) = FloatArray(x.size) { toFloatSample(x[it]) }

    fun resample(x: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || x.isEmpty()) return x
        val n = max(1, (x.size.toLong() * to / from).toInt())
        return ShortArray(n) { i ->
            val p = i.toDouble() * from / to
            val k = p.toInt()
            val a = x[min(k, x.size - 1)]
            val b = x[min(k + 1, x.size - 1)]
            (a + (b - a) * (p - k)).roundToInt().toShort()
        }
    }

    // ---------- Filters (RBJ biquads) ----------
    private fun biquad(x: FloatArray, b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double): FloatArray {
        val out = FloatArray(x.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in x.indices) {
            val v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x[i].toDouble(); y2 = y1; y1 = v
            out[i] = v.toFloat()
        }
        return out
    }

    fun highPass(x: FloatArray, rate: Int, freq: Double): FloatArray {
        val w = 2 * Math.PI * freq / rate
        val c = cos(w)
        val al = sin(w) / sqrt(2.0)
        return biquad(x, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
    }

    fun shelf(x: FloatArray, rate: Int, freq: Double, db: Double, high: Boolean): FloatArray {
        val a = 10.0.pow(db / 40)
        val w = 2 * Math.PI * freq / rate
        val c = cos(w)
        val k = 2 * sqrt(a) * sin(w) / sqrt(2.0)
        val s = if (high) -1.0 else 1.0
        return biquad(
            x,
            a * ((a + 1) - s * (a - 1) * c + k),
            s * 2 * a * ((a - 1) - s * (a + 1) * c),
            a * ((a + 1) - s * (a - 1) * c - k),
            (a + 1) + s * (a - 1) * c + k,
            -s * 2 * ((a - 1) + s * (a + 1) * c),
            (a + 1) + s * (a - 1) * c - k,
        )
    }

    /** Turns down the gaps between phrases. The threshold follows the take's own noise floor. */
    fun noiseGate(x: FloatArray, rate: Int): FloatArray {
        val block = max(1, (rate * 0.02).roundToInt())
        val count = x.size / block
        if (count == 0) return x.copyOf()
        val levels = FloatArray(count) { b ->
            var e = 0.0
            for (i in b * block until (b + 1) * block) e += (x[i] * x[i]).toDouble()
            sqrt(e / block).toFloat()
        }
        levels.sort()
        val threshold = (levels[floor(count * 0.1).toInt()] * 3).coerceIn(0.004f, 0.05f)
        val attack = exp(-1.0 / (rate * 0.005)).toFloat()
        val release = exp(-1.0 / (rate * 0.12)).toFloat()
        val out = FloatArray(x.size)
        var env = 0f
        var gain = 0.08f
        for (i in x.indices) {
            // look 10 ms ahead so the start of a note is not clipped
            val a = abs(x[min(x.size - 1, i + (block shr 1))])
            env = if (a > env) a else env * release + a * (1 - release)
            val target = if (env >= threshold) 1f else 0.08f
            val k = if (target > gain) attack else release
            gain = gain * k + target * (1 - k)
            out[i] = x[i] * gain
        }
        return out
    }

    /** Per-voice cleanup on the raw take. Returns the input itself when nothing is on. */
    fun applyEffects(x: ShortArray, rate: Int, lowCut: Boolean, gate: Boolean, bassDb: Double, trebleDb: Double): ShortArray {
        if (!lowCut && !gate && bassDb == 0.0 && trebleDb == 0.0) return x
        var y = toFloat(x)
        if (lowCut) y = highPass(y, rate, 70.0)
        if (gate) y = noiseGate(y, rate)
        if (bassDb != 0.0) y = shelf(y, rate, 250.0, bassDb, false)
        if (trebleDb != 0.0) y = shelf(y, rate, 4000.0, trebleDb, true)
        return toShort(y)
    }

    // ---------- Slow down without changing pitch (WSOLA) ----------
    fun timeStretch(x: ShortArray, speed: Double, rate: Int): ShortArray {
        if (abs(speed - 1) < 1e-3 || x.isEmpty()) return x
        val size = max(64, (rate * 0.043).roundToInt() and 1.inv())
        val hop = size shr 1
        val seek = size shr 2
        val n = (x.size / speed).roundToInt()
        val out = FloatArray(n + size)
        val win = FloatArray(size) { (0.5 - 0.5 * cos(2 * Math.PI * it / size)).toFloat() }
        fun at(i: Int) = if (i >= 0 && i < x.size) x[i] / 32768f else 0f
        var prev = -hop
        var o = 0
        var k = 0
        while (o < n) {
            val ideal = (k * hop * speed).roundToInt()
            var best = ideal
            if (k > 0) {
                val want = prev + hop // what would continue the last grain seamlessly
                fun score(cand: Int, step: Int): Float {
                    var dot = 0f
                    var e = 1e-9f
                    var i = 0
                    while (i < hop) {
                        val a = at(cand + i)
                        dot += a * at(want + i)
                        e += a * a
                        i += step
                    }
                    return dot / sqrt(e)
                }
                var top = Float.NEGATIVE_INFINITY
                var d = -seek
                while (d <= seek) {
                    val s = score(ideal + d, 4)
                    if (s > top) { top = s; best = ideal + d }
                    d += 4
                }
                val coarse = best
                top = Float.NEGATIVE_INFINITY
                for (f in -3..3) {
                    val s = score(coarse + f, 2)
                    if (s > top) { top = s; best = coarse + f }
                }
            }
            for (i in 0 until size) out[o + i] += at(best + i) * (if (k == 0 && i < hop) 1f else win[i])
            prev = best
            o += hop
            k++
        }
        return ShortArray(n) { toShortSample(out[it]) }
    }

    // ---------- Take editing ----------
    /** Moves a take into song time: positive frames = starts later. */
    fun shift(x: ShortArray, frames: Int): ShortArray {
        if (frames == 0) return x
        if (frames < 0) return x.copyOfRange(min(x.size, -frames), x.size)
        val out = ShortArray(x.size + frames)
        x.copyInto(out, frames)
        return out
    }

    /** Replaces old[start, start+new) with the new audio, keeping everything around it. */
    fun splice(old: ShortArray, fresh: ShortArray, start: Int, rate: Int): ShortArray {
        val end = start + fresh.size
        val out = old.copyOf(max(old.size, end))
        val fade = (rate * 0.01).roundToInt()
        for (i in fresh.indices) {
            var mix = 1f
            if (i < fade && start > 0) mix = i.toFloat() / fade
            if (fresh.size - i <= fade && end < old.size) mix = min(mix, (fresh.size - i).toFloat() / fade)
            val under = if (start + i < old.size) old[start + i] * (1 - mix) else 0f
            out[start + i] = (fresh[i] * mix + under).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    // ---------- Mixing ----------
    fun panLeft(pan: Float) = cos((pan.coerceIn(-1f, 1f) + 1) * Math.PI / 4).toFloat()
    fun panRight(pan: Float) = sin((pan.coerceIn(-1f, 1f) + 1) * Math.PI / 4).toFloat()

    fun softClip(v: Float): Float {
        val a = abs(v)
        if (a <= 0.9f) return v
        val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
        return if (v < 0) -y else y
    }

    /** Which voices are heard: solo wins over mute. */
    fun audible(tracks: List<Track>): List<Boolean> {
        val anySolo = tracks.any { it.solo }
        return tracks.map { if (anySolo) it.solo else !it.muted }
    }

    class Part(val gain: Float, val pan: Float)

    /** Gains and pans for practice mixes: "split" (me left, others right), "loud", or "without". */
    fun learningParts(count: Int, mine: Int, kind: String): List<Part> = List(count) { i ->
        val me = i == mine
        when (kind) {
            "split" -> Part(if (me) 1f else 0.8f, if (me) -1f else 1f)
            "loud" -> Part(if (me) 1.2f else 0.35f, 0f)
            else -> Part(if (me) 0f else 1f, 0f)
        }
    }

    // ---------- Pitch ----------
    private fun decimate(x: ShortArray, from: Int, count: Int, factor: Int): FloatArray {
        val n = count / factor
        return FloatArray(n) { i ->
            var s = 0f
            for (k in 0 until factor) s += x[from + i * factor + k] / 32768f
            s / factor
        }
    }

    /** YIN on one window. Returns Hz, or 0 when there is no clear note. */
    private fun yin(x: FloatArray, start: Int, rate: Double, d: FloatArray): Double {
        val maxTau = floor(rate / 60).toInt()
        val minTau = max(2, floor(rate / 1100).toInt())
        val w = maxTau * 2
        if (start + w + maxTau > x.size) return 0.0
        var energy = 0f
        for (i in start until start + w) energy += x[i] * x[i]
        if (sqrt(energy / w) < 0.008f) return 0.0
        d[0] = 1f
        var sum = 0f
        for (tau in 1..maxTau) {
            var s = 0f
            for (i in start until start + w) {
                val e = x[i] - x[i + tau]
                s += e * e
            }
            sum += s
            d[tau] = if (sum > 0) s * tau / sum else 1f
        }
        var tau = -1
        var t = minTau
        while (t <= maxTau) {
            if (d[t] < 0.15f) {
                while (t + 1 <= maxTau && d[t + 1] < d[t]) t++
                tau = t
                break
            }
            t++
        }
        if (tau < 0) return 0.0
        var better = tau.toDouble()
        if (tau > 1 && tau < maxTau) {
            val a = d[tau - 1]
            val b = d[tau]
            val c = d[tau + 1]
            val den = a - 2 * b + c
            if (den != 0f) better = tau + ((a - c) / (2 * den)).toDouble()
        }
        return rate / better
    }

    fun hzToMidi(hz: Double) = 69 + 12 * ln(hz / 440) / ln(2.0)
    fun midiToHz(midi: Double) = 440 * 2.0.pow((midi - 69) / 12)
    private val NAMES = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
    fun pitchClass(midi: Double) = NAMES[Math.floorMod(midi.roundToInt(), 12)]
    fun noteName(midi: Double) = pitchClass(midi) + (Math.floorDiv(midi.roundToInt(), 12) - 1)

    /** Latest pitch at the end of a buffer holding `size` valid samples, as a MIDI number (0 = none). */
    fun detectPitch(x: ShortArray, size: Int, rate: Int): Double {
        val f = max(1, rate / 12000)
        val r = rate.toDouble() / f
        val need = floor(r / 60).toInt() * 3
        if (size < need * f) return 0.0
        val y = decimate(x, size - need * f, need * f, f)
        val hz = yin(y, 0, r, FloatArray(floor(r / 60).toInt() + 1))
        return if (hz > 0) hzToMidi(hz) else 0.0
    }

    /** One MIDI value per PITCH_HOP_S over a whole take. */
    fun pitchTrack(x: ShortArray, rate: Int, cancelled: () -> Boolean = { false }): FloatArray {
        val f = max(1, rate / 12000)
        val y = decimate(x, 0, x.size, f)
        val r = rate.toDouble() / f
        val d = FloatArray(floor(r / 60).toInt() + 1)
        val out = FloatArray(floor(x.size.toDouble() / rate / PITCH_HOP_S).toInt())
        for (k in out.indices) {
            if (cancelled()) break
            val hz = yin(y, (k * PITCH_HOP_S * r).roundToInt(), r, d)
            out[k] = if (hz > 0) hzToMidi(hz).toFloat() else 0f
        }
        return out
    }

    // ---------- Tones ----------
    fun clickSound(rate: Int, accent: Boolean): FloatArray {
        val f = if (accent) 1760.0 else 1175.0
        return FloatArray((rate * 0.03).roundToInt()) { i ->
            (sin(2 * Math.PI * f * i / rate) * exp(-i / (rate * 0.006)) * 0.5).toFloat()
        }
    }

    /** One bar of metronome, ready to loop. */
    fun clickBar(rate: Int, bpm: Double, beats: Int): FloatArray {
        val beat = rate * 60 / bpm
        val out = FloatArray((beat * beats).roundToInt())
        for (b in 0 until beats) {
            val c = clickSound(rate, b == 0)
            val s = (b * beat).roundToInt()
            c.copyInto(out, s, 0, min(c.size, out.size - s))
        }
        return out
    }

    private val REED = doubleArrayOf(1.0, 0.7, 0.55, 0.35, 0.25, 0.15, 0.1)

    /** A seamless loop for the pitch pipe: a whole number of cycles, bright like a reed so it carries. */
    fun toneLoop(rate: Int, midi: Int): FloatArray {
        val hz = midiToHz(midi.toDouble())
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
        for (i in out.indices) out[i] *= 0.8f / peak
        return out
    }

    // ---------- Sync ----------
    private val CAL_TIMES = doubleArrayOf(0.25, 0.7, 1.3, 1.75, 2.45) // uneven, so only one delay lines up
    private const val CAL_CHIRP_S = 0.012

    private fun chirp(rate: Int): FloatArray {
        val n = (rate * CAL_CHIRP_S).roundToInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / rate
            val phase = 2 * Math.PI * (1000 * t + (3000 / (2 * CAL_CHIRP_S)) * t * t)
            (sin(phase) * sin(Math.PI * i / n) * 0.8).toFloat()
        }
    }

    fun calibrationSignal(rate: Int): FloatArray {
        val out = FloatArray((rate * 2.8).roundToInt())
        val c = chirp(rate)
        for (t in CAL_TIMES) c.copyInto(out, (t * rate).roundToInt())
        return out
    }

    class Delay(val ms: Double, val score: Double)

    /** How late the clicks arrive in a recording that started with the signal, or null if not heard. */
    fun findDelay(rec: ShortArray, rate: Int, minMs: Double, maxMs: Double): Delay? {
        val c = chirp(rate)
        var ce = 0.0
        for (v in c) ce += (v * v).toDouble()
        val energy = DoubleArray(rec.size + 1)
        for (i in rec.indices) {
            val v = rec[i] / 32768.0
            energy[i + 1] = energy[i] + v * v
        }
        fun score(lag: Int): Double {
            var total = 0.0
            for (t in CAL_TIMES) {
                val s = (t * rate).roundToInt() + lag
                if (s < 0 || s + c.size > rec.size) continue
                val e = energy[s + c.size] - energy[s]
                if (e < 1e-6) continue
                var dot = 0f
                for (i in c.indices) dot += c[i] * (rec[s + i] / 32768f)
                total += abs(dot) / sqrt(e * ce)
            }
            return total / CAL_TIMES.size
        }
        var best = 0.0
        var bestLag = 0
        for (lag in (minMs * rate / 1000).roundToInt()..(maxMs * rate / 1000).roundToInt()) {
            val s = score(lag)
            if (s > best) { best = s; bestLag = lag }
        }
        return if (best < 0.3) null else Delay(bestLag * 1000.0 / rate, best)
    }

    /** A position in an audio stream and the monotonic time at which it was (or will be) heard or captured. */
    class Stamp(val frame: Long, val nanos: Long)

    /**
     * Which captured frame lines up with output frame [outputFrame]: the one the mic picked up
     * at the moment that frame came out of the speaker or earbuds.
     */
    fun alignedInputFrame(output: Stamp, input: Stamp, outputFrame: Long, rate: Int): Long {
        val heardAt = output.nanos + (outputFrame - output.frame) * 1_000_000_000L / rate
        return input.frame + (heardAt - input.nanos) * rate / 1_000_000_000L
    }
}

/** Freeverb-style room, run block by block. [spread] decorrelates the two sides. */
class Reverb(rate: Int, spread: Int) {
    private val combs = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491).map { FloatArray(((it + spread) * rate / 44100.0).roundToInt()) }
    private val passes = intArrayOf(556, 441, 341).map { FloatArray(((it + spread) * rate / 44100.0).roundToInt()) }
    private val combAt = IntArray(combs.size)
    private val low = FloatArray(combs.size)
    private val passAt = IntArray(passes.size)

    fun process(input: FloatArray, out: FloatArray, count: Int) {
        for (i in 0 until count) {
            var sum = 0f
            for (c in combs.indices) {
                val d = combs[c]
                val p = combAt[c]
                val v = d[p]
                low[c] = v * 0.75f + low[c] * 0.25f
                d[p] = input[i] + low[c] * 0.82f
                sum += v / combs.size
                combAt[c] = if (p + 1 == d.size) 0 else p + 1
            }
            for (a in passes.indices) {
                val d = passes[a]
                val p = passAt[a]
                val v = d[p]
                d[p] = sum + v * 0.5f
                sum = v - sum
                passAt[a] = if (p + 1 == d.size) 0 else p + 1
            }
            out[i] = sum
        }
    }
}
