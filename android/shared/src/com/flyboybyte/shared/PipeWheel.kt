package com.flyboybyte.shared

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Thirteen round keys on a black disc, low note at the bottom left, like a chromatic pitch pipe.
 * Reports when a key goes down (or the finger slides to another) and when the finger lifts.
 */
@SuppressLint("ClickableViewAccessibility")
class PipeWheel(context: Context) : View(context) {
    var low = 60
        set(v) { field = v; invalidate() }
    /** The key that is sounding, or -1. */
    var sounding = -1
        set(v) { field = v; invalidate() }
    /** The last note played, shown in the middle. */
    var chosen = -1
        set(v) { field = v; invalidate() }
    var hint = "Hold a key"
        set(v) { field = v; invalidate() }

    var onDown: (Int) -> Unit = {}
    var onUp: () -> Unit = {}

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pressed = -1
    private val arc = RectF()
    private val head = Path()
    private var cx = 0f
    private var cy = 0f
    private var ring = 0f
    private var keyR = 0f

    init {
        contentDescription = "Pitch pipe keys"
        isClickable = true
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val cap = (380 * d).roundToInt()
        val h = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) min(w, cap) else MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val size = min(w, h).toFloat()
        cx = w / 2f
        cy = h / 2f
        ring = size * 0.385f
        keyR = size * 0.079f
    }

    private fun keyCenter(k: Int): Pair<Float, Float> {
        val a = Math.PI / 2 + (k + 0.5) * 2 * Math.PI / 13
        return (cx + ring * cos(a)).toFloat() to (cy + ring * sin(a)).toFloat()
    }

    /** Nearest key to a touch, with a generous reach; -1 if it is in no key's area. */
    private fun keyAt(x: Float, y: Float): Int {
        var best = -1
        var bestDistance = keyR * 1.55f
        for (k in 0 until 13) {
            val (kx, ky) = keyCenter(k)
            val dist = hypot(x - kx, y - ky)
            if (dist < bestDistance) { best = k; bestDistance = dist }
        }
        return best
    }

    override fun onDraw(c: Canvas) {
        val size = min(width, height).toFloat()
        // the body
        paint.style = Paint.Style.FILL
        paint.color = Look.BODY
        c.drawCircle(cx, cy, size * 0.495f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * d
        paint.color = Look.EDGE
        c.drawCircle(cx, cy, size * 0.495f, paint)
        paint.strokeWidth = 1 * d
        c.drawCircle(cx, cy, size * 0.2f, paint)

        // the middle
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.color = if (sounding >= 0) Look.BRASS else Look.TEXT
        paint.textSize = size * 0.15f
        paint.isFakeBoldText = true
        val shown = if (sounding >= 0) sounding else chosen
        if (shown >= 0) {
            c.drawText(Tone.name(shown), cx, cy + size * 0.03f, paint)
            paint.isFakeBoldText = false
            paint.color = Look.DIM
            paint.textSize = size * 0.045f
            c.drawText("${Tone.name(shown)}${Math.floorDiv(shown, 12) - 1}", cx, cy + size * 0.095f, paint)
        } else {
            paint.isFakeBoldText = false
            paint.color = Look.DIM
            paint.textSize = size * 0.048f
            c.drawText(hint, cx, cy + size * 0.015f, paint)
        }

        drawArrow(c, size)

        // the keys
        for (k in 0 until 13) {
            val midi = low + k
            val (x, y) = keyCenter(k)
            val on = midi == sounding
            paint.style = Paint.Style.FILL
            paint.color = if (on) Look.BRASS else Look.HOLE
            c.drawCircle(x, y, keyR, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (if (on || midi == chosen) 2.5f else 1.5f) * d
            paint.color = if (on) Look.BRASS else if (midi == chosen) Look.TEXT else Look.EDGE
            c.drawCircle(x, y, keyR, paint)
            paint.style = Paint.Style.FILL
            paint.color = if (on) Look.ON_BRASS else Look.TEXT
            paint.isFakeBoldText = true
            val name = Tone.name(midi)
            paint.textSize = keyR * (if (name.length > 1) 0.92f else 1.05f)
            c.drawText(name, x, y + paint.textSize * 0.35f, paint)
        }
        paint.isFakeBoldText = false
        paint.textAlign = Paint.Align.LEFT
    }

    /** A clockwise arrow inside the keys: going round that way, the notes get higher. */
    private fun drawArrow(c: Canvas, size: Float) {
        val r = size * 0.252f
        val start = 118f
        val sweep = 292f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = size * 0.011f
        paint.color = Look.DIM
        arc.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(arc, start, sweep, false, paint)

        val end = Math.toRadians((start + sweep).toDouble())
        val ex = cx + r * cos(end).toFloat()
        val ey = cy + r * sin(end).toFloat()
        // unit vectors along the arc (clockwise) and away from the middle
        val tx = -sin(end).toFloat()
        val ty = cos(end).toFloat()
        val nx = cos(end).toFloat()
        val ny = sin(end).toFloat()
        val long = size * 0.052f
        val half = size * 0.029f
        head.reset()
        head.moveTo(ex + tx * long, ey + ty * long)
        head.lineTo(ex + nx * half, ey + ny * half)
        head.lineTo(ex - nx * half, ey - ny * half)
        head.close()
        paint.style = Paint.Style.FILL
        c.drawPath(head, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val k = keyAt(e.x, e.y)
                if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                if (k >= 0 && k != pressed) {
                    pressed = k
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onDown(low + k)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pressed >= 0) {
                    pressed = -1
                    onUp()
                }
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick() = super.performClick()
}
