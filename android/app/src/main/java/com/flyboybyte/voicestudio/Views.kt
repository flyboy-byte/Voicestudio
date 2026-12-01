package com.flyboybyte.voicestudio

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

interface TimelineActions {
    fun seekTo(seconds: Double)
    fun tapVoice(index: Int, seconds: Double)
    fun nudgeVoice(index: Int, nudgeMs: Int, finished: Boolean)
}

/** Shared drawing and touch handling for anything laid out along song time. */
@SuppressLint("ViewConstructor")
abstract class TimelineView(context: Context, protected val s: Session, private val actions: TimelineActions) : View(context) {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val d = resources.displayMetrics.density
    protected open val inset = 0f
    /** Set for a voice lane: taps choose it and, while aligning, drags move it. */
    protected open val voice = -1
    protected open val seeksOnDown = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var startNudge = 0

    protected fun x(t: Double): Float {
        val (a, len) = s.span()
        return inset + ((t - a) / len).toFloat() * (width - inset)
    }

    private fun timeAt(px: Float): Double {
        val (a, len) = s.span()
        return a + ((px - inset) / (width - inset)).coerceIn(0f, 1f) * len
    }

    private val aligning get() = voice >= 0 && s.aligning == voice

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (s.recording != null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                if (voice >= 0) startNudge = s.song.tracks[voice].nudgeMs
                if (aligning || seeksOnDown) parent.requestDisallowInterceptTouchEvent(true)
                if (seeksOnDown) actions.seekTo(timeAt(e.x))
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                if (!moved && abs(dx) > slop && abs(dx) > abs(e.y - downY)) {
                    moved = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (!moved) return true
                if (aligning) {
                    val ms = startNudge + (dx / width * s.span().second * 1000).roundToInt()
                    actions.nudgeVoice(voice, ms.coerceIn(-10000, 600000), false)
                } else actions.seekTo(timeAt(e.x))
            }
            MotionEvent.ACTION_UP -> {
                if (aligning) {
                    if (moved) actions.nudgeVoice(voice, s.song.tracks[voice].nudgeMs, true)
                } else if (!moved && abs(e.y - downY) <= slop) {
                    if (voice >= 0) actions.tapVoice(voice, timeAt(e.x)) else if (!seeksOnDown) actions.seekTo(timeAt(e.x))
                }
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

@SuppressLint("ViewConstructor")
class RulerView(context: Context, s: Session, actions: TimelineActions) : TimelineView(context, s, actions) {
    override val seeksOnDown = true
    private val triangle = Path()

    init {
        contentDescription = "Timeline. Drag to move the playhead."
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val (a, len) = s.span()
        val loopA = s.loop.a
        val loopB = s.loop.b
        if (loopA != null && loopB != null) {
            paint.color = if (s.loop.on) 0x553ECF8E else 0x18FFFFFF
            canvas.drawRect(x(loopA), 0f, x(loopB), h, paint)
        }
        val step = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0).firstOrNull { it / len * width >= 52 * d } ?: 300.0
        paint.color = Palette.DIM
        paint.textSize = 11 * d
        var t = ceil(a / step) * step
        while (t < a + len) {
            if (t >= 0) {
                canvas.drawRect(x(t), h - 8 * d, x(t) + d, h, paint)
                val label = if (step < 1) "%.1f".format(t) else "%d:%02d".format(t.toInt() / 60, t.roundToInt() % 60)
                canvas.drawText(label, min(x(t) + 3 * d, width - 28 * d), 12 * d, paint)
            }
            t += step
        }
        paint.color = -1
        val p = x(s.playhead)
        triangle.rewind()
        triangle.moveTo(p - 6 * d, h - 10 * d)
        triangle.lineTo(p + 6 * d, h - 10 * d)
        triangle.lineTo(p, h)
        triangle.close()
        canvas.drawPath(triangle, paint)
    }
}

@SuppressLint("ViewConstructor")
class WaveView(context: Context, s: Session, actions: TimelineActions, private val index: Int) : TimelineView(context, s, actions) {
    override val voice get() = index

    init {
        contentDescription = "${s.song.tracks[index].name} waveform"
    }

    private fun bar(canvas: Canvas, px: Float, level: Float) {
        val h = height.toFloat()
        val size = max(1.5f * d, min(1f, level.pow(0.7f)) * (h - 4 * d))
        canvas.drawRoundRect(px, (h - size) / 2, px + 2 * d, (h + size) / 2, d, d, paint)
    }

    override fun onDraw(canvas: Canvas) {
        if (index >= s.takes.size) return
        val h = height.toFloat()
        val (a, len) = s.span()
        paint.color = 0x10FFFFFF
        canvas.drawRect(0f, h / 2, width.toFloat(), h / 2 + d, paint)
        val loopA = s.loop.a
        val loopB = s.loop.b
        if (s.loop.on && loopA != null && loopB != null) {
            paint.color = 0x143ECF8E
            canvas.drawRect(x(loopA), 0f, x(loopB), h, paint)
        }
        val recording = s.recording
        val data = s.takes[index]
        if (recording != null && recording.index == index) {
            // what is being sung right now, drawn over the take it will replace
            paint.color = Palette.voice(index)
            for (p in recording.trace) bar(canvas, x(p.t), p.level)
        } else if (data == null) {
            paint.color = Palette.DIM
            paint.textSize = 13 * d
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(if (index == s.selected) "Press the red button to sing this part" else "Empty. Tap to choose", width / 2f, h / 2 - 5 * d, paint)
            paint.textAlign = Paint.Align.LEFT
        } else {
            paint.color = Palette.voice(index)
            val nudge = s.song.tracks[index].nudgeMs / 1000.0
            val step = 3 * d
            var px = 0f
            while (px < width) {
                val from = floor((a + px / width * len - nudge) * RATE).toLong()
                val to = floor((a + (px + step) / width * len - nudge) * RATE).toLong()
                if (to > 0 && from < data.size) {
                    var peak = 0
                    val stride = max(1L, (to - from) / 64)
                    var k = max(0L, from)
                    while (k < to && k < data.size) {
                        peak = max(peak, abs(data[k.toInt()].toInt()))
                        k += stride
                    }
                    bar(canvas, px, peak / 32768f)
                }
                px += step
            }
        }
        paint.color = -1
        val p = x(s.playhead)
        canvas.drawRect(p - d, 0f, p + d, h, paint)
    }
}

/** Piano-roll view: every voice's sung pitch on one grid, so you can see the chord. */
@SuppressLint("ViewConstructor")
class RollView(context: Context, s: Session, actions: TimelineActions) : TimelineView(context, s, actions) {
    override val inset get() = 34 * d
    private val path = Path()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        contentDescription = "Notes sung by each voice over time"
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val on = Dsp.audible(s.song.tracks)
        var low = 127.0
        var high = 0.0
        fun scan(m: Double) {
            if (m > 0) { low = min(low, m); high = max(high, m) }
        }
        for (take in s.takes) {
            val p = s.pitches[take ?: continue] ?: continue
            for (m in p) scan(m.toDouble())
        }
        val recording = s.recording
        recording?.trace?.forEach { scan(it.midi) }
        if (high == 0.0) { low = s.song.keyNote - 8.0; high = s.song.keyNote + 8.0 }
        var lo = floor(low).toInt() - 2
        var hi = ceil(high).toInt() + 2
        while (hi - lo < 14) { lo--; hi++ }
        val row = h / (hi - lo + 1)
        fun y(m: Double) = (h - (m - lo + 0.5) / (hi - lo + 1) * h).toFloat()
        paint.textSize = 11 * d
        for (m in lo..hi) {
            val natural = Math.floorMod(m, 12) in intArrayOf(0, 2, 4, 5, 7, 9, 11)
            val key = Math.floorMod(m - s.song.keyNote, 12) == 0
            val top = y(m.toDouble()) - row / 2
            if (natural) { paint.color = 0x08FFFFFF; canvas.drawRect(inset, top, w, top + row, paint) }
            if (key) { paint.color = 0x223ECF8E; canvas.drawRect(inset, top, w, top + row, paint) }
            if (if (row >= 11 * d) natural else Math.floorMod(m, 12) == 0) {
                paint.color = if (key) Palette.GO else Palette.DIM
                canvas.drawText(Dsp.noteName(m.toDouble()), 5 * d, y(m.toDouble()) + 4 * d, paint)
            }
        }
        canvas.save()
        canvas.clipRect(inset, 0f, w, h)

        var lastT = -1.0
        var lastM = 0.0
        fun point(t: Double, m: Double) {
            if (m <= 0) { lastM = 0.0; return }
            if (lastM > 0 && abs(m - lastM) < 1.5 && t - lastT < 0.12) path.lineTo(x(t), y(m))
            else { path.moveTo(x(t), y(m)); path.lineTo(x(t) + 0.5f, y(m)) }
            lastT = t
            lastM = m
        }
        // the chosen voice is drawn last so it stays on top
        for (i in s.takes.indices.sortedBy { it == s.selected }) {
            val take = s.takes[i] ?: continue
            val p = s.pitches[take] ?: continue
            if (recording?.index == i) continue
            val nudge = s.song.tracks[i].nudgeMs / 1000.0
            path.rewind(); lastM = 0.0
            for (k in p.indices) point(k * Dsp.PITCH_HOP_S + nudge, p[k].toDouble())
            line.color = Palette.voice(i)
            line.alpha = if (on[i]) 242 else 64
            line.strokeWidth = (if (i == s.selected) 5f else 3.5f) * d
            canvas.drawPath(path, line)
        }
        if (recording != null) {
            path.rewind(); lastM = 0.0
            for (p in recording.trace) point(p.t, p.midi)
            line.color = Palette.voice(recording.index)
            line.strokeWidth = 6 * d
            canvas.drawPath(path, line)
        }
        paint.color = -1
        canvas.drawRect(x(s.playhead) - d, 0f, x(s.playhead) + d, h, paint)
        canvas.restore()
    }
}

/** Tuning needle above a level bar, shown while recording. */
class MeterView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density
    private var cents = 0f
    private var hasNote = false
    private var level = 0f
    private var shader: Shader? = null

    fun show(midi: Double, level: Float) {
        hasNote = midi > 0
        cents = if (hasNote) (midi - Math.round(midi)).toFloat() else 0f
        this.level = level
        contentDescription = if (hasNote) "${(cents * 100).roundToInt()} cents from ${Dsp.pitchClass(midi)}" else "Listening"
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(0xFF5A2A38.toInt(), 0xFF4A4420.toInt(), 0xFF1F5A42.toInt(), 0xFF4A4420.toInt(), 0xFF5A2A38.toInt()),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        paint.shader = shader
        canvas.drawRoundRect(0f, 3 * d, w, 13 * d, 5 * d, 5 * d, paint)
        paint.shader = null
        paint.color = if (hasNote) -1 else 0x4DFFFFFF
        val px = ((0.5f + cents) * w).coerceIn(3 * d, w - 3 * d)
        canvas.drawRoundRect(px - 3 * d, 0f, px + 3 * d, 16 * d, 3 * d, 3 * d, paint)
        paint.color = Palette.RAISED
        canvas.drawRoundRect(0f, 24 * d, w, 30 * d, 3 * d, 3 * d, paint)
        paint.color = if (level > 0.97f) Palette.REC else if (level > 0.7f) Palette.WARN else Palette.GO
        canvas.drawRoundRect(0f, 24 * d, w * min(1f, level.pow(0.5f)), 30 * d, 3 * d, 3 * d, paint)
    }
}

/** Thirteen round keys on a circle, the low note at the bottom left, the chosen note in the middle. */
@SuppressLint("ViewConstructor")
class PitchWheel(context: Context, low: Int, private val chosen: Int, play: (Int) -> Unit) : ViewGroup(context) {
    private val hub = context.button(hubText()) { play(chosen) }
    private fun hubText() = SpannableString("${Dsp.pitchClass(chosen.toDouble())}\nplay").apply {
        val line = indexOf('\n')
        setSpan(RelativeSizeSpan(1.6f), 0, line, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(RelativeSizeSpan(0.5f), line, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(Palette.DIM), line, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private val keys = List(13) { k ->
        val midi = low + k
        context.button(Dsp.pitchClass(midi.toDouble()), if (midi == chosen) Style.ON else Style.PLAIN) { play(midi) }.apply {
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minHeight = 0
            textSize = 17f
            background = context.pressable(if (midi == chosen) Palette.GO else Palette.RAISED, 100, if (midi == chosen) 0 else Palette.LINE)
            contentDescription = Dsp.noteName(midi.toDouble())
        }
    }

    init {
        hub.textSize = 30f
        hub.background = context.pressable(Palette.BG, 200, Palette.GO)
        hub.contentDescription = "Play ${Dsp.noteName(chosen.toDouble())}"
        addView(hub)
        keys.forEach(::addView)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val size = min(MeasureSpec.getSize(widthSpec), context.dp(340))
        fun exactly(v: Float) = MeasureSpec.makeMeasureSpec(v.roundToInt(), MeasureSpec.EXACTLY)
        hub.measure(exactly(size * 0.44f), exactly(size * 0.44f))
        for (key in keys) key.measure(exactly(size * 0.165f), exactly(size * 0.165f))
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), size)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cx = (r - l) / 2f
        val cy = (b - t) / 2f
        fun place(view: View, x: Float, y: Float) {
            val left = (x - view.measuredWidth / 2f).roundToInt()
            val top = (y - view.measuredHeight / 2f).roundToInt()
            view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
        }
        place(hub, cx, cy)
        val radius = (b - t) * 0.41f
        keys.forEachIndexed { k, key ->
            val a = Math.PI / 2 + (k + 0.5) * 2 * Math.PI / 13
            place(key, cx + radius * cos(a).toFloat(), cy + radius * sin(a).toFloat())
        }
    }
}
