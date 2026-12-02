package com.flyboybyte.shared

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Shows where the phone's media volume is, so you know before you play. Moves with the volume
 * buttons, and dragging on it sets the volume.
 */
class VolumeMeter(context: Context) : View(context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val icon = Path()
    private var level = 0f
    private var max = 1
    private val bars = 16
    private val density = resources.displayMetrics.density

    /** 0 to 1. Public so a screen test can read it. */
    val fraction get() = level

    init {
        isFocusable = true
        read()
    }

    private fun read() {
        max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
        if (now != level) {
            level = now
            invalidate()
        }
        contentDescription = "Media volume, ${(level * 100).roundToInt()} percent"
    }

    // The volume buttons are not announced to the app, so look every moment while on screen.
    private val poll = object : Runnable {
        override fun run() {
            read()
            postDelayed(this, 250)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        read()
        postDelayed(poll, 250)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(poll)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val h = (44 * density).roundToInt()
        setMeasuredDimension(getDefaultSize(0, widthSpec), resolveSize(h, heightSpec))
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val d = density
        val low = level in 0.0001f..0.3f
        val lit = when {
            level <= 0f -> Look.WARN
            low -> Look.WARN
            else -> Look.BRASS
        }

        // speaker
        paint.style = Paint.Style.FILL
        paint.color = if (level <= 0f) Look.WARN else Look.TEXT
        val cx = 18 * d
        val cy = h / 2
        icon.reset()
        icon.moveTo(cx - 9 * d, cy - 4 * d)
        icon.lineTo(cx - 4 * d, cy - 4 * d)
        icon.lineTo(cx + 2 * d, cy - 9 * d)
        icon.lineTo(cx + 2 * d, cy + 9 * d)
        icon.lineTo(cx - 4 * d, cy + 4 * d)
        icon.lineTo(cx - 9 * d, cy + 4 * d)
        icon.close()
        c.drawPath(icon, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * d
        paint.strokeCap = Paint.Cap.ROUND
        if (level > 0f) {
            box.set(cx - 3 * d, cy - 5 * d, cx + 9 * d, cy + 5 * d)
            c.drawArc(box, -50f, 100f, false, paint)
            if (level > 0.5f) {
                box.set(cx - 5 * d, cy - 10 * d, cx + 14 * d, cy + 10 * d)
                c.drawArc(box, -50f, 100f, false, paint)
            }
        } else {
            c.drawLine(cx + 6 * d, cy - 5 * d, cx + 14 * d, cy + 5 * d, paint)
            c.drawLine(cx + 14 * d, cy - 5 * d, cx + 6 * d, cy + 5 * d, paint)
        }

        // bars
        val label = if (level <= 0f) "Muted" else "${(level * 100).roundToInt()}%"
        paint.style = Paint.Style.FILL
        paint.textSize = 14 * d
        val labelWidth = paint.measureText("Muted")
        val left = 42 * d
        val right = w - labelWidth - 12 * d
        val gap = 3 * d
        val bw = (right - left - gap * (bars - 1)) / bars
        val on = (level * bars).roundToInt()
        for (i in 0 until bars) {
            val x = left + i * (bw + gap)
            val tall = h * (0.34f + 0.46f * i / (bars - 1))
            box.set(x, cy + tall / 2 - tall, x + bw, cy + tall / 2)
            paint.color = if (i < on) lit else Look.EDGE
            c.drawRoundRect(box, bw / 2, bw / 2, paint)
        }
        paint.color = if (level <= 0f || low) Look.WARN else Look.TEXT
        paint.textAlign = Paint.Align.RIGHT
        c.drawText(label, w - 4 * d, cy + 5 * d, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val left = 42 * density
        val right = width - 70 * density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        val f = ((e.x - left) / (right - left)).coerceIn(0f, 1f)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (f * max).roundToInt(), 0)
        read()
        return true
    }

    override fun performClick() = super.performClick()
}
