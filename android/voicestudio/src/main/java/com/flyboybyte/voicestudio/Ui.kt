package com.flyboybyte.voicestudio

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

object Palette {
    const val BG = 0xFF000000.toInt()
    const val CARD = 0xFF111111.toInt()
    const val RAISED = 0xFF1E1E1E.toInt()
    const val LINE = 0xFF343434.toInt()
    const val TEXT = 0xFFF1EDE4.toInt()
    const val DIM = 0xFF9A968D.toInt()
    const val REC = 0xFFFF4D5E.toInt()
    const val GO = 0xFF3ECF8E.toInt()
    const val ON_GO = 0xFF06281A.toInt()
    const val WARN = 0xFFFFC857.toInt()
    private val VOICES = intArrayOf(
        0xFFFFB454.toInt(), 0xFF58C4FF.toInt(), 0xFF7EE081.toInt(), 0xFFD99BFF.toInt(),
        0xFFFF8FB1.toInt(), 0xFF4FE0D0.toInt(), 0xFFF2E266.toInt(), 0xFFA8B6FF.toInt(),
    )

    fun voice(i: Int) = VOICES[i % VOICES.size]
}

enum class Style { PLAIN, PRIMARY, DANGER, ON, CHIP }

fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).roundToInt()

fun Context.shape(color: Int, radius: Int, stroke: Int = 0, strokeWidth: Int = 1) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (stroke != 0) setStroke(dp(strokeWidth), stroke)
}

fun Context.pressable(color: Int, radius: Int, stroke: Int = 0) =
    RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape(color, radius, stroke), shape(-1, radius))

fun Context.text(value: CharSequence, size: Float = 16f, color: Int = Palette.TEXT, bold: Boolean = false) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

fun TextView.oneLine() = apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

fun Context.button(label: CharSequence, style: Style = Style.PLAIN, onClick: () -> Unit) = TextView(this).apply {
    text = label
    textSize = if (style == Style.CHIP) 14f else 15f
    gravity = Gravity.CENTER
    minHeight = dp(if (style == Style.CHIP) 40 else 44)
    minWidth = dp(44)
    setPadding(dp(14), dp(8), dp(14), dp(8))
    paint(style)
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

fun TextView.paint(style: Style) {
    val c = context
    val (fill, ink) = when (style) {
        Style.PRIMARY, Style.ON -> Palette.GO to Palette.ON_GO
        Style.DANGER -> Palette.RAISED to 0xFFFF8A95.toInt()
        Style.CHIP -> Palette.CARD to Palette.TEXT
        Style.PLAIN -> Palette.RAISED to Palette.TEXT
    }
    background = c.pressable(fill, if (style == Style.CHIP) 20 else 10, if (style == Style.CHIP) Palette.LINE else 0)
    setTextColor(ink)
    typeface = if (style == Style.PRIMARY || style == Style.ON) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    isSelected = style == Style.ON
}

fun Context.iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
    setImageResource(icon)
    contentDescription = label
    background = pressable(Color.TRANSPARENT, 24)
    minimumWidth = dp(48)
    minimumHeight = dp(48)
    setOnClickListener { onClick() }
}

fun Context.column(vararg children: View?) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    for (c in children) if (c != null) addView(c)
}

/** Children share the width equally. */
fun Context.row(vararg children: View?, gap: Int = 8) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    children.filterNotNull().forEachIndexed { i, c ->
        addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(gap) })
    }
}

/** Rows of [perRow] equally sized buttons. */
fun Context.grid(children: List<View>, perRow: Int) = column(
    *children.chunked(perRow).map { chunk ->
        val padded: List<View> = chunk + List(perRow - chunk.size) { View(this).apply { visibility = View.INVISIBLE } }
        row(*padded.toTypedArray()).apply { setPadding(0, 0, 0, dp(8)) }
    }.toTypedArray(),
)

fun Context.heading(value: String) = text(value, 13f, Palette.DIM, true).apply { setPadding(0, dp(10), 0, 0) }
fun Context.note(value: String) = text(value, 14f, Palette.DIM)

fun Context.slider(label: String, min: Int, max: Int, value: Int, show: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
    val out = text(show(value), 15f, Palette.DIM)
    val bar = SeekBar(this).apply {
        this.min = min
        this.max = max
        progress = value
        minimumHeight = dp(40)
        contentDescription = label
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                out.text = show(p)
                if (fromUser) onChange(p)
            }

            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }
    val top = LinearLayout(this).apply {
        addView(text(label, 15f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(out)
    }
    return column(top, bar)
}

fun Context.check(label: String, value: Boolean, onChange: (Boolean) -> Unit) = CheckBox(this).apply {
    text = label
    textSize = 15f
    isChecked = value
    minHeight = dp(48)
    setOnCheckedChangeListener { _, on -> onChange(on) }
}

/** A set of buttons where one stays highlighted. */
fun <T> Context.choice(options: List<Pair<T, String>>, current: T, perRow: Int, onPick: (T) -> Unit): LinearLayout {
    val buttons = mutableListOf<TextView>()
    options.forEach { (value, label) ->
        buttons.add(button(label, if (value == current) Style.ON else Style.PLAIN) {
            buttons.forEachIndexed { i, b -> b.paint(if (options[i].first == value) Style.ON else Style.PLAIN) }
            onPick(value)
        })
    }
    return grid(buttons, perRow)
}

fun Context.field(value: String, hint: String, multiline: Boolean = false) = EditText(this).apply {
    setText(value)
    this.hint = hint
    textSize = 16f
    setTextColor(Palette.TEXT)
    setHintTextColor(Palette.DIM)
    background = shape(Palette.BG, 10, Palette.LINE)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    if (multiline) {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minLines = 10
        gravity = Gravity.TOP
    } else {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
    }
}

fun Context.spinner(labels: List<String>, selected: Int, onPick: (Int) -> Unit) = Spinner(this).apply {
    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).apply {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }
    setSelection(selected.coerceIn(0, labels.size - 1))
    background = pressable(Palette.RAISED, 10)
    minimumHeight = dp(48)
    var shown = selectedItemPosition
    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (position != shown) { shown = position; onPick(position) }
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }
}

/** A bottom sheet: title, close button and scrolling content. */
class Sheet(context: Context) : Dialog(context, android.R.style.Theme_Material_Dialog) {
    private val c = context
    private val title = c.text("", 19f, bold = true)
    private val body = c.column()
    private val scroll = ScrollView(context)

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val head = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(c.iconButton(R.drawable.ic_close, "Close") { dismiss() })
        }
        // room on the right for the scroll bar; holding focus stops the keyboard opening by itself
        body.setPadding(0, 0, c.dp(8), c.dp(20))
        body.isFocusableInTouchMode = true
        scroll.addView(body)
        val all = c.column(head, scroll)
        all.setPadding(c.dp(18), c.dp(8), c.dp(10), 0)
        all.background = GradientDrawable().apply {
            setColor(Palette.CARD)
            val r = c.dp(20).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        setContentView(all)
        window?.run {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            decorView.setPadding(0, 0, 0, 0)
            setGravity(Gravity.BOTTOM)
        }
    }

    fun fill(heading: String, vararg children: View?) {
        title.text = heading
        body.removeAllViews()
        for (child in children) if (child != null) {
            body.addView(child, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = c.dp(8) })
        }
        scroll.scrollTo(0, 0)
        show()
        body.requestFocus()
        val screen = c.resources.displayMetrics
        window?.setLayout(minOf(screen.widthPixels, c.dp(560)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
