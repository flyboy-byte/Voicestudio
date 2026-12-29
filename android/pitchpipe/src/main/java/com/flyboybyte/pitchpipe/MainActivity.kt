package com.flyboybyte.pitchpipe

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.flyboybyte.shared.Look
import com.flyboybyte.shared.PipeWheel
import com.flyboybyte.shared.Tone
import com.flyboybyte.shared.UpdateBanner
import com.flyboybyte.shared.Updater
import com.flyboybyte.shared.VolumeMeter
import java.util.Locale
import kotlin.math.roundToInt

/** One screen: volume, the thirteen keys, and two switches. Built in code so it opens at once. */
class MainActivity : Activity() {
    internal val pipe = Pipe()
    internal val updater by lazy { Updater(this, "flyboy-byte/Voicestudio", "pitchpipe-v") }
    private val prefs by lazy { getSharedPreferences("pipe", Context.MODE_PRIVATE) }
    internal lateinit var wheel: PipeWheel
    private lateinit var modeRow: LinearLayout

    private fun dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).roundToInt()
    internal fun hold() = prefs.getString("mode", "hold") == "hold"
    internal fun low() = 60
    internal fun a4() = prefs.getFloat("a4", 440f).toDouble()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContentView(build())
        applyWake()
        // after the first picture is on screen: get the notes ready, then look for updates
        window.decorView.post {
            Thread({ pipe.warm(low(), a4()) }, "warm").start()
        }
    }

    override fun onStart() {
        super.onStart()
        updater.checkIfDue()
    }

    override fun onStop() {
        super.onStop()
        pipe.stop()
        wheel.sounding = -1
    }

    // ---------- Screen ----------
    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Look.BLACK)
            setPadding(dp(16), dp(8), dp(16), dp(12))
            setOnApplyWindowInsetsListener { v, insets ->
                val pad = dp(16)
                if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(i.left + pad, i.top + dp(8), i.right + pad, i.bottom + dp(12))
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(insets.systemWindowInsetLeft + pad, insets.systemWindowInsetTop + dp(8), insets.systemWindowInsetRight + pad, insets.systemWindowInsetBottom + dp(12))
                }
                insets
            }
        }

        root.addView(UpdateBanner(this, updater), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label("Pitch Pipe", 18f, Look.TEXT, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(label("Settings", 15f, Look.DIM).apply {
            setPadding(dp(12), dp(10), dp(4), dp(10))
            setOnClickListener { settings() }
        })
        root.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        root.addView(VolumeMeter(this), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })

        wheel = PipeWheel(this).apply {
            low = low()
            hint = if (hold()) "Hold a key" else "Tap a key"
            onDown = { midi ->
                if (!hold() && pipe.now == midi) {
                    pipe.stop()
                } else {
                    pipe.start(midi)
                    chosen = midi
                }
                sounding = pipe.now
                if (pipe.failed) hint = "No sound. Check the volume."
            }
            onUp = {
                if (hold()) {
                    pipe.stop()
                    sounding = -1
                }
            }
        }
        root.addView(wheel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(8) })

        modeRow = segments(listOf("hold" to "Play while I hold", "keep" to "Keep sounding"), { if (hold()) "hold" else "keep" }) { v ->
            prefs.edit().putString("mode", v).apply()
            pipe.stop()
            wheel.sounding = -1
            wheel.hint = if (hold()) "Hold a key" else "Tap a key"
            redrawSegments()
        }
        root.addView(modeRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))

        return root
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun round(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private val segmentSets = ArrayList<Triple<LinearLayout, List<Pair<String, String>>, () -> String>>()

    private fun segments(options: List<Pair<String, String>>, current: () -> String, pick: (String) -> Unit): LinearLayout {
        val row = LinearLayout(this)
        segmentSets.add(Triple(row, options, current))
        for ((value, text) in options) {
            row.addView(label(text, 16f, Look.TEXT, true).apply {
                gravity = Gravity.CENTER
                contentDescription = text
                setOnClickListener { pick(value) }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (value != options.first().first) marginStart = dp(8) })
        }
        paint(row, options, current())
        return row
    }

    private fun paint(row: LinearLayout, options: List<Pair<String, String>>, current: String) {
        for ((i, o) in options.withIndex()) {
            val on = o.first == current
            val view = row.getChildAt(i) as TextView
            view.background = round(if (on) Look.BRASS else Look.HOLE, 24, if (on) 0 else Look.EDGE)
            view.setTextColor(if (on) Look.ON_BRASS else Look.TEXT)
        }
    }

    private fun redrawSegments() = segmentSets.forEach { (row, options, current) -> paint(row, options, current()) }

    private fun applyWake() {
        if (prefs.getBoolean("awake", true)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---------- Settings ----------
    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun tuningText(v: Int) = String.format(Locale.US, "A = %d Hz", v)
        val tuning = label(tuningText(a4().roundToInt()), 16f, Look.TEXT)
        val slider = SeekBar(this).apply {
            max = 12
            progress = a4().roundToInt() - 435
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    tuning.text = tuningText(435 + p)
                    if (fromUser) {
                        prefs.edit().putFloat("a4", (435 + p).toFloat()).apply()
                        pipe.stop()
                        wheel.sounding = -1
                        Thread({ pipe.warm(low(), a4()) }, "warm").start()
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        val awake = CheckBox(this).apply {
            text = "Keep the screen on"
            isChecked = prefs.getBoolean("awake", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("awake", on).apply(); applyWake() }
        }
        val auto = CheckBox(this).apply {
            text = "Look for updates when the app opens"
            isChecked = updater.auto
            setOnCheckedChangeListener { _, on -> updater.auto = on }
        }
        val status = label("Version ${updater.version}", 14f, Look.DIM)
        val check = label("Check for updates", 16f, Look.BRASS, true).apply {
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener {
                status.text = "Checking…"
                updater.check { found ->
                    when (found) {
                        is Updater.Found.Newer -> status.text = "Version ${found.update.version} is out. See the top of the screen."
                        is Updater.Found.UpToDate -> status.text = "You have the newest version, ${updater.version}."
                        is Updater.Found.Failed -> status.text = "Could not check: ${found.reason}"
                    }
                }
            }
        }
        box.addView(label("Tuning", 13f, Look.DIM, true))
        box.addView(tuning)
        box.addView(slider)
        box.addView(awake)
        box.addView(label("Updates", 13f, Look.DIM, true).apply { setPadding(0, dp(12), 0, 0) })
        box.addView(auto)
        box.addView(check)
        box.addView(status)
        box.addView(label("Updates come from this app's releases on GitHub. Nothing else is sent, and Android asks before it installs.", 13f, Look.DIM).apply { setPadding(0, dp(8), 0, 0) })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Settings").setView(box).setPositiveButton("Done", null).show()
    }
}
