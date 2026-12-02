package com.flyboybyte.shared

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * "Version X is available" at the top of the screen: what's new, Update, and a close button. The whole
 * update happens here: progress, errors and retry. Hidden when there is nothing to offer.
 */
class UpdateBanner(context: Context, private val updater: Updater) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Number) = (v.toFloat() * d).roundToInt()

    private val title = text(16f, Look.TEXT, true)
    private val notes = text(14f, Look.DIM, false)
    private val status = text(14f, Look.TEXT, false)
    private val action = text(15f, Look.ON_BRASS, true)
    private val close = text(18f, Look.DIM, false)
    private var expanded = false

    private val refresh = { render() }

    init {
        orientation = VERTICAL
        setPadding(dp(14), dp(10), dp(8), dp(12))
        background = GradientDrawable().apply {
            setColor(Look.HOLE)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Look.BRASS)
        }
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        close.text = "✕"
        close.contentDescription = "Not now"
        close.setPadding(dp(14), dp(6), dp(10), dp(6))
        close.setOnClickListener { Updater.offer?.let { updater.skipped = it.version } }
        top.addView(close)
        addView(top)
        addView(notes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        action.gravity = Gravity.CENTER
        action.setPadding(dp(16), dp(10), dp(16), dp(10))
        action.background = GradientDrawable().apply { setColor(Look.BRASS); cornerRadius = dp(22).toFloat() }
        addView(action, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        notes.setOnClickListener { expanded = !expanded; render() }
        visibility = GONE
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Updater.observe(refresh)
        render()
    }

    override fun onDetachedFromWindow() {
        Updater.stopObserving(refresh)
        super.onDetachedFromWindow()
    }

    private fun render() {
        val offer = Updater.offer
        val state = Updater.state
        val busy = state is Updater.State.Downloading || state is Updater.State.Verifying || state is Updater.State.Confirming
        if (offer == null || (offer.version == updater.skipped && !busy && state !is Updater.State.Failed)) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        val mb = when {
            offer.bytes <= 0 -> ""
            offer.bytes < 1048576 -> " (${offer.bytes / 1024} KB)"
            else -> " (${"%.1f".format(offer.bytes / 1048576.0)} MB)"
        }
        title.text = "Version ${offer.version} is available$mb"
        notes.visibility = if (offer.notes.isBlank() || busy) GONE else VISIBLE
        notes.text = if (expanded) offer.notes else offer.notes.lines().take(2).joinToString("\n") + if (offer.notes.lines().size > 2) " …" else ""
        close.visibility = if (busy) GONE else VISIBLE
        when (state) {
            is Updater.State.Downloading -> { status.text = "Downloading… ${state.percent}%"; show(null) }
            is Updater.State.Verifying -> { status.text = "Checking the download…"; show(null) }
            is Updater.State.Confirming -> { status.text = "Confirm the install when Android asks."; show(null) }
            is Updater.State.Failed -> { status.text = state.message; show("Try again") }
            else -> { status.text = ""; show("Update") }
        }
        status.visibility = if (status.text.isEmpty()) GONE else VISIBLE
    }

    private fun show(label: String?) {
        action.visibility = if (label == null) GONE else VISIBLE
        action.text = label ?: ""
        action.setOnClickListener {
            Updater.reset()
            updater.install()
        }
    }
}
