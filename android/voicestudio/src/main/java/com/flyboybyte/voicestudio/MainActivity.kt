package com.flyboybyte.voicestudio

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "VoiceStudio"
private const val ASK_MIC = 1

class MainActivity : Activity(), TimelineActions {
    internal lateinit var store: Store
    internal lateinit var engine: AudioEngine
    internal val s = Session()
    internal val main = Handler(Looper.getMainLooper())
    /** Slow audio work: preparing playback, finishing takes, exporting. */
    internal val work = Executors.newSingleThreadExecutor()
    /** Everything that writes or reads song files, in order. */
    internal val disk = Executors.newSingleThreadExecutor()
    private val analysis = Executors.newSingleThreadExecutor { r -> Thread(r, "pitch").apply { priority = Thread.MIN_PRIORITY } }
    internal lateinit var sheet: Sheet
    internal val updater by lazy { com.flyboybyte.shared.Updater(this, "flyboy-byte/Voicestudio", "voicestudio-v") }
    private var ready = false
    private var closed = false

    // ---------- Views ----------
    private lateinit var songTitle: TextView
    private lateinit var pipeLabel: TextView
    private lateinit var tempoChip: TextView
    private lateinit var reverbChip: TextView
    private lateinit var speedChip: TextView
    private lateinit var loopChip: TextView
    private lateinit var locked: List<View>
    private lateinit var recPanel: LinearLayout
    private lateinit var recNote: TextView
    private lateinit var recPhase: TextView
    private lateinit var recHint: TextView
    private lateinit var recLyrics: TextView
    private lateinit var recLyricsScroll: ScrollView
    private lateinit var meter: MeterView
    private lateinit var wavesTab: TextView
    private lateinit var notesTab: TextView
    private lateinit var chord: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var ruler: RulerView
    private lateinit var lanesScroll: ScrollView
    private lateinit var lanes: LinearLayout
    private lateinit var notesBox: LinearLayout
    private lateinit var legend: LinearLayout
    private lateinit var roll: RollView
    private val waves = ArrayList<WaveView>()
    private lateinit var playButton: android.widget.ImageButton
    private lateinit var startButton: android.widget.ImageButton
    private lateinit var recordDot: View
    private lateinit var recordLabel: TextView
    private lateinit var recordFrom: TextView
    private lateinit var curTime: TextView
    private lateinit var durTime: TextView
    private lateinit var snack: LinearLayout
    private lateinit var snackText: TextView
    private lateinit var snackAction: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(File(filesDir, "songs"))
        engine = AudioEngine(this)
        engine.onInterrupted = { if (s.recording != null) finishRecording() else { stopPlayback(); renderTransport() } }
        sheet = Sheet(this)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        setContentView(build())
        restoreFiles(state)
        val prefs = getPreferences(MODE_PRIVATE)
        disk.execute {
            val all = store.list()
            val song = all.firstOrNull { it.id == prefs.getString("song", null) } ?: all.firstOrNull() ?: createSong(all)
            val takes = loadTakes(song)
            main.post { show(song, takes) }
        }
    }

    override fun onStop() {
        super.onStop()
        if (s.recording != null) finishRecording() else stopPlayback()
        engine.stopTone()
        if (ready) {
            flush()
            // give the write a moment before the process can be reclaimed
            runCatching { disk.submit {}.get(2, TimeUnit.SECONDS) }
        }
    }

    override fun onStart() {
        super.onStart()
        updater.checkIfDue()
        if (ready) renderTransport()
    }

    override fun onDestroy() {
        closed = true
        sheet.dismiss()
        engine.release()
        analysis.shutdownNow()
        work.shutdown()
        disk.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        saveFiles(out)
    }

    @Deprecated("The framework's own result callback, as the app has no AndroidX")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        // a picker can return before the song has loaded again after the app was reclaimed
        if (ready) handleResult(request, result, data) else main.postDelayed({ handleResult(request, result, data) }, 800)
    }

    /** Runs [job] away from the screen, then [done] back on it. Shows a message if it fails. */
    internal fun <T> background(job: () -> T, failure: String, done: (T) -> Unit) {
        work.execute {
            try {
                val result = job()
                main.post { if (!closed) done(result) }
            } catch (e: Throwable) {
                // includes running out of memory on a very long song
                Log.e(TAG, failure, e)
                main.post { if (!closed) say(failure) }
            }
        }
    }

    // ---------- Layout ----------
    private fun build(): View {
        songTitle = text("Voice Studio", 22f, bold = true).oneLine().apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_down, 0)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            background = pressable(0, 10)
            setOnClickListener { songsSheet() }
        }
        val menu = iconButton(R.drawable.ic_more, "Menu") { menuSheet() }
        // icon and words centred together
        fun action(label: TextView, icon: Int, style: Style, run: () -> Unit) = LinearLayout(this).apply {
            val ink = if (style == Style.PRIMARY) Palette.ON_GO else Palette.TEXT
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            background = pressable(if (style == Style.PRIMARY) Palette.GO else Palette.RAISED, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { run() }
            addView(ImageView(context).apply { setImageResource(icon); setColorFilter(ink) }, dp(20), dp(20))
            label.setTextColor(ink)
            addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(5) })
        }
        fun words(value: String) = text(value, 15f, bold = true).oneLine()
        pipeLabel = words("Pitch")
        val newSong = action(words("New song"), R.drawable.ic_plus, Style.PLAIN) { startNewSong() }
        val pipe = action(pipeLabel, R.drawable.ic_note, Style.PLAIN) { pitchSheet() }
        val export = action(words("Export"), R.drawable.ic_share, Style.PRIMARY) { exportSheet() }
        val titleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), dp(4), 0)
            addView(LinearLayout(context).apply { addView(songTitle, WRAP_CONTENT, WRAP_CONTENT) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menu)
        }
        val actions = row(newSong, pipe, export).apply { setPadding(dp(12), dp(2), dp(12), dp(4)) }
        val updateBanner = com.flyboybyte.shared.UpdateBanner(this, updater)
        val header = column(updateBanner, titleRow, actions)
        (updateBanner.layoutParams as android.view.ViewGroup.MarginLayoutParams).setMargins(dp(12), dp(8), dp(12), dp(4))

        tempoChip = button("", Style.CHIP) { tempoSheet() }
        reverbChip = button("", Style.CHIP) { reverbSheet() }
        speedChip = button("", Style.CHIP) { speedSheet() }
        loopChip = button("", Style.CHIP) { loopSheet() }
        val chipRow = LinearLayout(this).apply {
            setPadding(dp(12), dp(4), dp(4), dp(8))
            val all = listOf(tempoChip, reverbChip, speedChip, loopChip,
                button("Lyrics", Style.CHIP) { lyricsSheet() }, button("Sound setup", Style.CHIP) { setupSheet() })
            for (c in all) addView(c, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        val chips = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }

        // recording panel
        recNote = text("–", 42f, bold = true).apply { gravity = Gravity.CENTER }
        recPhase = text("", 16f, bold = true)
        recHint = text("", 12f, Palette.WARN)
        meter = MeterView(this)
        val info = column(recPhase)
        info.addView(meter, LinearLayout.LayoutParams(MATCH_PARENT, dp(32)).apply { topMargin = dp(6) })
        info.addView(recHint)
        val recTop = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(10), dp(8))
            addView(recNote, dp(88), WRAP_CONTENT)
            addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button("Discard") { discardRecording() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
        }
        recLyrics = text("", 20f).apply { setLineSpacing(0f, 1.3f); setPadding(dp(4), dp(8), dp(4), 0) }
        recLyricsScroll = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels / 4, MeasureSpec.AT_MOST))
            }
        }.apply { addView(recLyrics) }
        recPanel = column(recTop, recLyricsScroll).apply { setPadding(dp(12), 0, dp(12), dp(8)); visibility = View.GONE }

        wavesTab = button("Waves") { s.notesView = false; render() }
        notesTab = button("Notes") { s.notesView = true; s.aligning = -1; render() }
        val tabs = LinearLayout(this).apply {
            background = shape(Palette.CARD, 12)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(wavesTab, WRAP_CONTENT, dp(40))
            addView(notesTab, WRAP_CONTENT, dp(40))
        }
        chord = text("", 18f, bold = true).oneLine().apply { gravity = Gravity.END }
        val viewBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(14), dp(6))
            addView(tabs)
            addView(chord, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        }

        bannerText = text("", 14f, Palette.WARN)
        banner = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = shape(0xFF3A2F12.toInt(), 10)
            setPadding(dp(12), dp(4), dp(6), dp(4))
            addView(bannerText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button("Done") { s.aligning = -1; render() })
            visibility = View.GONE
        }

        ruler = RulerView(this, s, this)
        lanes = column()
        val add = button("+  Add a voice") { addVoice() }.apply { background = pressable(0, 10, Palette.LINE); setTextColor(Palette.DIM) }
        val hint = text("Wear earbuds so the other voices stay out of your mic.", 14f, Palette.DIM).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(12)) }
        val addBox = column(add).apply { setPadding(0, dp(8), 0, 0) }
        lanesScroll = ScrollView(this).apply { addView(column(lanes, addBox, hint)) }
        legend = LinearLayout(this)
        roll = RollView(this, s, this)
        val legendScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(legend) }
        notesBox = column(legendScroll)
        notesBox.addView(FrameLayout(this).apply {
            background = shape(Palette.CARD, 14)
            clipToOutline = true
            addView(roll, MATCH_PARENT, MATCH_PARENT)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(8) })

        val stage = FrameLayout(this).apply {
            addView(lanesScroll, MATCH_PARENT, MATCH_PARENT)
            addView(notesBox, MATCH_PARENT, MATCH_PARENT)
        }
        val body = column(banner)
        body.addView(ruler, MATCH_PARENT, dp(30))
        body.addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        body.setPadding(dp(12), 0, dp(12), 0)

        // transport
        curTime = text("0:00.0", 13f, Palette.DIM)
        durTime = text("0:00.0", 13f, Palette.DIM).apply { gravity = Gravity.END }
        val times = LinearLayout(this).apply {
            addView(curTime, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(durTime, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        startButton = iconButton(R.drawable.ic_start, "Back to start") { seekTo(0.0) }.apply { background = pressable(Palette.RAISED, 30) }
        playButton = iconButton(R.drawable.ic_play, "Play") { togglePlay() }.apply { background = pressable(Palette.RAISED, 30) }
        recordDot = View(this)
        recordLabel = text("Sing", 18f, -1, true).oneLine()
        recordFrom = text("", 13f, -1, true)
        val record = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = pressable(Palette.REC, 30)
            isClickable = true
            isFocusable = true
            setPadding(dp(16), 0, dp(16), 0)
            addView(recordDot, dp(18), dp(18))
            val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            words.addView(recordLabel, WRAP_CONTENT, WRAP_CONTENT)
            words.addView(recordFrom, WRAP_CONTENT, WRAP_CONTENT)
            addView(words, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
            setOnClickListener { toggleRecord() }
        }
        val transport = LinearLayout(this).apply {
            setPadding(0, dp(6), 0, 0)
            addView(startButton, LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(10) })
            addView(playButton, LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(10) })
            addView(record, LinearLayout.LayoutParams(0, dp(60), 1f))
        }
        val footer = column(times, transport).apply {
            setPadding(dp(12), dp(6), dp(12), dp(10))
            setBackgroundColor(0xFF0C0C14.toInt())
        }

        val page = column(header, chips, recPanel, viewBar)
        page.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        page.addView(footer)
        locked = listOf(songTitle, newSong, pipe, export, menu, add) + (0 until chipRow.childCount).map { chipRow.getChildAt(it) }

        snackText = text("", 15f, Palette.BG)
        snackAction = button("Undo") {}.apply { background = pressable(Palette.BG, 8); setTextColor(-1) }
        snack = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = shape(Palette.TEXT, 12)
            setPadding(dp(14), dp(6), dp(6), dp(6))
            addView(snackText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
            addView(snackAction)
            visibility = View.GONE
            elevation = dp(8).toFloat()
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(page, MATCH_PARENT, MATCH_PARENT)
            addView(snack, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(106)) })
            // Android 15 draws apps edge to edge, so keep clear of the system bars ourselves.
            setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    v.setPadding(i.left, i.top, i.right, i.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
    }

    // ---------- Messages ----------
    private val hideSnack = Runnable { snack.visibility = View.GONE }

    internal fun say(message: String, action: String? = null, onAction: () -> Unit = {}) {
        snackText.text = message
        snackAction.visibility = if (action == null) View.GONE else View.VISIBLE
        snackAction.text = action
        snackAction.setOnClickListener { snack.visibility = View.GONE; onAction() }
        snack.visibility = View.VISIBLE
        snack.announceForAccessibility(message)
        main.removeCallbacks(hideSnack)
        main.postDelayed(hideSnack, if (action == null) 3500 else 7000)
    }

    // ---------- Songs ----------
    private val saveLater = Runnable { flush() }

    internal fun save() {
        s.song.updated = System.currentTimeMillis()
        main.removeCallbacks(saveLater)
        main.postDelayed(saveLater, 300)
    }

    /** Forgets unsaved edits, for when the open song is being deleted. */
    internal fun discardChanges() {
        main.removeCallbacks(saveLater)
        ready = false
    }

    internal fun flush() {
        main.removeCallbacks(saveLater)
        if (!ready) return
        val id = s.song.id
        val json = s.song.toJson().toString()
        disk.execute {
            try {
                store.saveText(id, json)
            } catch (e: Exception) {
                Log.e(TAG, "save", e)
                main.post { say("Could not save. Is the phone out of space?") }
            }
        }
    }

    /** Call on the disk thread. */
    internal fun createSong(existing: List<Song>): Song {
        val song = Song(store.newId())
        val names = existing.map { it.name }
        var n = 2
        while (song.name in names) song.name = "My song ${n++}"
        song.updated = System.currentTimeMillis()
        store.save(song)
        return song
    }

    /** Call on the disk thread. */
    private fun loadTakes(song: Song): MutableList<ShortArray?> =
        song.tracks.map { t -> t.file?.let { store.readTake(song.id, it, RATE) } }.toMutableList()

    /** Switches to a song; [pick] chooses it on the disk thread. */
    internal fun openSong(pick: () -> Song) {
        stopPlayback()
        flush()
        ready = false
        disk.execute {
            try {
                val song = pick()
                val takes = loadTakes(song)
                main.post { if (!closed) show(song, takes) }
            } catch (e: Throwable) {
                Log.e(TAG, "open", e)
                main.post { ready = true; say(e.message ?: "Could not open that song.") }
            }
        }
    }

    private fun show(song: Song, takes: MutableList<ShortArray?>) {
        if (closed) return
        s.song = song
        s.takes = takes
        s.selected = max(0, takes.indexOfFirst { it == null })
        s.playhead = 0.0
        s.speed = 1.0
        s.aligning = -1
        s.loop = Session.Loop()
        ready = true
        getPreferences(MODE_PRIVATE).edit().putString("song", song.id).apply()
        render()
        analyse()
    }

    /** Makes [data] the take of voice [i], keeping the one it replaces for undo. */
    internal fun setTake(i: Int, data: ShortArray?, nudgeMs: Int, done: () -> Unit = {}) {
        val id = s.song.id
        val track = s.song.tracks[i]
        val file = data?.let { "t" + store.newId() + ".wav" }
        disk.execute {
            try {
                if (data != null) store.writeTake(id, file!!, data, RATE)
                main.post {
                    if (closed || s.song.id != id || s.song.tracks.getOrNull(i) !== track) return@post
                    val dropped = track.prev?.file
                    track.prev = Previous(track.file, track.nudgeMs)
                    track.file = file
                    track.nudgeMs = nudgeMs
                    s.takes[i] = data
                    takeChanged()
                    if (dropped != null) disk.execute { store.deleteTake(id, dropped) }
                    done()
                }
            } catch (e: Exception) {
                Log.e(TAG, "take", e)
                main.post { say("Could not store that take. Is the phone out of space?") }
            }
        }
    }

    /** Swaps the current take with the one before it, so a second undo brings it back. */
    internal fun undoTake(i: Int, done: () -> Unit = {}) {
        val id = s.song.id
        val track = s.song.tracks.getOrNull(i) ?: return
        val back = track.prev ?: return
        disk.execute {
            val data = back.file?.let { store.readTake(id, it, RATE) }
            main.post {
                if (closed || s.song.id != id || s.song.tracks.getOrNull(i) !== track) return@post
                track.prev = Previous(track.file, track.nudgeMs)
                track.file = back.file
                track.nudgeMs = back.nudgeMs
                s.takes[i] = data
                takeChanged()
                done()
            }
        }
    }

    private fun takeChanged() {
        save()
        flush()
        render()
        analyse()
        restart()
    }

    private fun analyse() {
        for (take in s.takes) {
            if (take == null || s.pitches.containsKey(take)) continue
            s.pitches[take] = FloatArray(0) // marks it as being worked on
            analysis.execute {
                val values = Dsp.pitchTrack(take, RATE) { Thread.currentThread().isInterrupted }
                main.post { s.pitches[take] = values; refresh() }
            }
        }
    }

    /** The header button. Nothing is lost, because the song being left is already saved. */
    internal fun startNewSong() {
        if (!ready || s.recording != null) return
        if (s.takes.all { it == null } && s.song.lyrics.isEmpty()) {
            say("This song is still empty. Sing away.")
            return
        }
        val last = s.song.id
        openSong { createSong(store.list()) }
        say("New song. The last one is under Songs.", "Go back") {
            openSong { store.load(last) ?: throw java.io.IOException("That song could not be read.") }
        }
    }

    internal fun addVoice() {
        if (s.song.tracks.size >= Song.MAX_TRACKS || s.recording != null || !ready) return
        stopPlayback()
        val used = s.song.tracks.map { it.name }
        var n = s.song.tracks.size + 1
        while ("Voice $n" in used) n++
        s.song.tracks.add(Track("Voice $n"))
        s.takes.add(null)
        s.selected = s.takes.size - 1
        save()
        render()
    }

    internal fun removeVoice(i: Int) {
        stopPlayback()
        val id = s.song.id
        val t = s.song.tracks.removeAt(i)
        s.takes.removeAt(i)
        val files = listOfNotNull(t.file, t.prev?.file)
        disk.execute { files.forEach { store.deleteTake(id, it) } }
        s.selected = min(s.selected, s.takes.size - 1)
        s.aligning = -1
        synchronized(prepared) { prepared.clear() }
        save()
        render()
    }

    // ---------- Drawing ----------
    internal fun render() {
        if (!ready) return
        songTitle.text = s.song.name
        renderChips()
        renderLanes()
        for ((tab, chosen) in listOf(wavesTab to !s.notesView, notesTab to s.notesView)) {
            tab.background = pressable(if (chosen) Palette.RAISED else Palette.CARD, 10)
            tab.setTextColor(if (chosen) Palette.TEXT else Palette.DIM)
            tab.isSelected = chosen
        }
        lanesScroll.visibility = if (s.notesView) View.GONE else View.VISIBLE
        notesBox.visibility = if (s.notesView) View.VISIBLE else View.GONE
        banner.visibility = if (s.aligning >= 0) View.VISIBLE else View.GONE
        renderBanner()
        val recording = s.recording != null
        for (v in locked) {
            v.isEnabled = !recording
            v.alpha = if (recording) 0.35f else 1f
        }
        renderTransport()
        refresh()
    }

    private fun renderBanner() {
        if (s.aligning >= 0) bannerText.text = "Drag ${s.song.tracks[s.aligning].name} to line it up: ${s.song.tracks[s.aligning].nudgeMs} ms"
    }

    private fun renderChips() {
        val song = s.song
        pipeLabel.text = "Pitch " + Dsp.pitchClass(song.keyNote.toDouble())
        tempoChip.text = "${song.bpm} bpm" + (if (song.countIn) " · count-in" else "") + (if (song.click) " · click" else "")
        reverbChip.text = "Reverb ${(song.reverb * 100).roundToInt()}%"
        speedChip.text = "Speed ${(s.speed * 100).roundToInt()}%"
        loopChip.text = if (s.loop.on) "Loop ${formatTime(s.loop.a!!)}–${formatTime(s.loop.b!!)}" else "Loop"
        for ((chip, on) in listOf(tempoChip to song.click, speedChip to (s.speed != 1.0), loopChip to s.loop.on)) {
            chip.background = pressable(Palette.CARD, 20, if (on) Palette.GO else Palette.LINE)
            chip.setTextColor(if (on) Palette.GO else Palette.TEXT)
        }
    }

    private fun dot(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL
        setColor(color)
        setSize(dp(12), dp(12))
    }

    private fun renderLanes() {
        lanes.removeAllViews()
        legend.removeAllViews()
        waves.clear()
        val on = Dsp.audible(s.song.tracks)
        val recording = s.recording != null
        s.song.tracks.forEachIndexed { i, t ->
            val color = Palette.voice(i)
            val name = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = pressable(0, 8)
                isClickable = true
                isFocusable = true
                setOnClickListener { select(i) }
                addView(ImageView(context).apply { setImageDrawable(dot(color)) })
                addView(text(t.name, 16f, bold = true).oneLine(), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 0f).apply { marginStart = dp(8) })
                val take = s.takes[i]
                if (take != null) addView(text(formatTime(take.size.toDouble() / RATE), 13f, Palette.DIM).oneLine(), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            }
            fun toggle(label: String, value: Boolean, fill: Int, description: String, flip: () -> Unit) = button(label) {
                flip(); applyMix(); save(); render()
            }.apply {
                setPadding(0, 0, 0, 0)
                minHeight = 0
                typeface = Typeface.DEFAULT_BOLD
                background = pressable(if (value) fill else Palette.RAISED, 9)
                setTextColor(if (value) Palette.BG else Palette.TEXT)
                contentDescription = "$description ${t.name}" + if (value) ", on" else ""
                isEnabled = !recording
            }
            val mute = toggle("M", t.muted, Palette.WARN, "Mute") { t.muted = !t.muted }
            val solo = toggle("S", t.solo, Palette.GO, "Solo") { t.solo = !t.solo }
            val more = iconButton(R.drawable.ic_more, "Settings for ${t.name}") { select(i); voiceSheet(i) }.apply {
                background = pressable(Palette.RAISED, 9)
                minimumWidth = 0
                minimumHeight = 0
                isEnabled = !recording
            }
            val head = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(name, LinearLayout.LayoutParams(0, dp(40), 1f))
                for (b in listOf<View>(mute, solo, more)) addView(b, LinearLayout.LayoutParams(dp(46), dp(40)).apply { marginStart = dp(6) })
            }
            val wave = WaveView(this, s, this, i).apply { alpha = if (on[i]) 1f else 0.35f }
            waves.add(wave)
            val card = column(head)
            card.addView(wave, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { topMargin = dp(2) })
            card.setPadding(dp(8), dp(5), dp(8), dp(6))
            card.background = shape(if (i == s.selected) 0xFF1F1F30.toInt() else Palette.CARD, 14, if (i == s.selected) color else 0, 2)
            lanes.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

            val key = button(t.name) { if (i == s.selected) voiceSheet(i) else select(i) }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(dot(color), null, null, null)
                compoundDrawablePadding = dp(6)
                background = pressable(Palette.CARD, 10, if (i == s.selected) color else 0)
                alpha = if (on[i]) 1f else 0.45f
                isEnabled = !recording
            }
            legend.addView(key, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
    }

    /** Redraws everything that follows the playhead. */
    internal fun refresh() {
        if (!ready) return
        ruler.invalidate()
        if (s.notesView) roll.invalidate() else waves.forEach { it.invalidate() }
        curTime.text = formatTime(s.playhead)
        durTime.text = formatTime(s.duration())
        val sounding = ArrayList<Pair<Double, Int>>()
        if (s.recording == null) {
            val on = Dsp.audible(s.song.tracks)
            for (i in s.takes.indices) {
                val m = if (on[i]) s.noteAt(i, s.playhead) else 0.0
                if (m > 0) sounding.add(m to i)
            }
        }
        val label = SpannableStringBuilder()
        for ((m, i) in sounding.sortedBy { it.first }) {
            val from = label.length
            label.append(Dsp.pitchClass(m)).append("  ")
            label.setSpan(ForegroundColorSpan(Palette.voice(i)), from, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        chord.text = label
    }

    private var shownTransport = ""

    internal fun renderTransport() {
        if (!ready) return
        val recording = s.recording != null
        val t = s.song.tracks[s.selected]
        val label = if (recording) "Stop" else (if (s.takes[s.selected] != null) "Re-sing " else "Sing ") + t.name
        val from = if (!recording && s.playhead > 0.05) "from " + formatTime(s.playhead) else ""
        val key = "$label|$from|$playing"
        if (key == shownTransport) return
        shownTransport = key
        recordLabel.text = label
        recordFrom.text = from
        recordFrom.visibility = if (from.isEmpty()) View.GONE else View.VISIBLE
        recordDot.background = shape(-1, if (recording) 3 else 9)
        playButton.setImageResource(if (playing && !recording) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = if (playing) "Pause" else "Play"
        for (b in listOf(playButton, startButton)) {
            b.isEnabled = !recording
            b.alpha = if (recording) 0.4f else 1f
        }
    }

    internal fun select(i: Int) {
        if (s.recording != null) return
        s.selected = i
        render()
    }

    // ---------- Timeline touch ----------
    override fun seekTo(seconds: Double) {
        if (!ready || s.recording != null) return
        s.playhead = seconds.coerceIn(0.0, max(s.duration(), 0.0))
        if (playing) restart(s.playhead)
        renderTransport()
        refresh()
    }

    override fun tapVoice(index: Int, seconds: Double) {
        if (index != s.selected) select(index) else seekTo(seconds)
    }

    override fun nudgeVoice(index: Int, nudgeMs: Int, finished: Boolean) {
        s.song.tracks[index].nudgeMs = nudgeMs
        applyMix()
        renderBanner()
        refresh()
        if (finished) save()
    }

    // ---------- Playback ----------
    private class Effects(val lowCut: Boolean, val gate: Boolean, val bass: Double, val treble: Double) {
        constructor(t: Track) : this(t.lowCut, t.gate, t.bassDb, t.trebleDb)

        val key get() = "$lowCut $gate $bass $treble"
    }

    private class Ready(val raw: ShortArray, val effects: String, val cleaned: ShortArray, val speed: Double, val out: ShortArray)

    private val prepared = HashMap<Int, Ready>()

    /** Effects and speed applied to a take, remembered per voice. Safe on any thread. */
    private fun prepare(i: Int, raw: ShortArray, fx: Effects, speed: Double): ShortArray {
        val old = synchronized(prepared) { prepared[i] }
        val same = old != null && old.raw === raw && old.effects == fx.key
        if (same && old!!.speed == speed) return old.out
        val cleaned = if (same) old!!.cleaned else Dsp.applyEffects(raw, RATE, fx.lowCut, fx.gate, fx.bass, fx.treble)
        val out = Dsp.timeStretch(cleaned, speed, RATE)
        synchronized(prepared) { prepared[i] = Ready(raw, fx.key, cleaned, speed, out) }
        return out
    }

    /** True from the press of Play until playback ends, including the moment of preparing. */
    private var playing = false
    private var generation = 0
    private var mixer: Mixer? = null
    private var mixerVoices: List<Int> = emptyList()
    private var mixerSpeed = 1.0

    private fun frames(seconds: Double, speed: Double = 1.0) = (seconds / speed * RATE).roundToInt()

    /** Volume, mute, solo, pan, timing and reverb change while playing. */
    internal fun applyMix() {
        val m = mixer ?: return
        val on = Dsp.audible(s.song.tracks)
        m.voices.forEachIndexed { n, v ->
            val i = mixerVoices[n]
            val t = s.song.tracks.getOrNull(i) ?: return@forEachIndexed
            v.gain = if (on[i]) t.volume.toFloat() else 0f
            v.pan = t.pan.toFloat()
            v.offset = frames(t.nudgeMs / 1000.0, mixerSpeed)
        }
        m.reverb = s.song.reverb.toFloat()
    }

    /** Swaps in newly processed audio without stopping. */
    internal fun effectsChanged(i: Int) {
        val m = mixer ?: return
        if (!playing) return
        val n = mixerVoices.indexOf(i)
        val raw = s.takes.getOrNull(i)
        if (n < 0 || raw == null) return
        val fx = Effects(s.song.tracks[i])
        val speed = mixerSpeed
        background({ prepare(i, raw, fx, speed) }, "Could not apply that effect.") { if (mixer === m) m.voices[n].data = it }
    }

    private fun startPlayback(from: Double) {
        if (!ready) return
        playing = true
        val mine = ++generation
        val speed = s.speed
        val voices = s.takes.mapIndexedNotNull { i, raw -> raw?.let { Triple(i, it, Effects(s.song.tracks[i])) } }
        val loop = s.loop.takeIf { it.on }?.let { frames(it.a!!, speed) to frames(it.b!!, speed) }
        val click = if (s.song.click) Dsp.clickBar(RATE, s.song.bpm * speed, s.song.beats) else null
        renderTransport()
        background({ voices.map { (i, raw, fx) -> Mixer.Voice(prepare(i, raw, fx, speed), 0f, 0f, 0) } }, "Could not start playback.") { list ->
            if (mine != generation || !playing) return@background
            val m = Mixer(RATE, list, frames(from, speed), loop?.first ?: 0, loop?.second ?: 0, click)
            mixer = m
            mixerVoices = voices.map { it.first }
            mixerSpeed = speed
            applyMix()
            engine.play(m) {
                playing = false
                mixer = null
                s.playhead = 0.0
                renderTransport()
                refresh()
            }
            frame()
        }
    }

    private fun position(): Double? {
        val m = mixer ?: return null
        if (engine.activeMixer !== m) return null
        return m.songFrame(engine.heardFrames()).toDouble() * mixerSpeed / RATE
    }

    internal fun stopPlayback() {
        if (s.recording != null) return
        main.removeCallbacks(restartNow)
        restartPending = false
        position()?.let { s.playhead = max(0.0, it) }
        playing = false
        generation++
        mixer = null
        engine.stop()
    }

    private var restartPending = false
    private var restartAt: Double? = null
    private val restartNow = Runnable {
        restartPending = false
        if (!playing || s.recording != null) return@Runnable
        val at = restartAt ?: position() ?: s.playhead
        restartAt = null
        mixer = null
        engine.stop()
        startPlayback(at)
    }

    /** Re-creates playback after a change that cannot be applied live, at most a few times a second. */
    internal fun restart(at: Double? = null) {
        if (!playing || s.recording != null) return
        if (at != null) restartAt = at
        if (restartPending) return
        restartPending = true
        main.postDelayed(restartNow, 150)
    }

    private fun togglePlay() {
        if (!ready || s.recording != null || starting) return
        if (playing) {
            stopPlayback()
            renderTransport()
            refresh()
            return
        }
        if (s.takes.all { it == null }) {
            say("Sing a part first.")
            return
        }
        engine.stopTone()
        if (s.playhead >= s.duration() - 0.05) s.playhead = 0.0
        startPlayback(s.playhead)
    }

    // ---------- Recording ----------
    private var starting = false
    private var songStartFrame = 0L
    private var leadFrames = 0
    private var beatFrames = 0
    private var countBeats = 0
    private var note = 0.0
    private var silentFrames = 0
    private var clippedAt = 0L
    private var noEarbuds = false

    private fun toggleRecord() {
        if (!ready || starting) return
        if (s.recording != null) {
            finishRecording()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK_MIC)
            return
        }
        beginRecording()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code != ASK_MIC) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginRecording()
        else say("Voice Studio needs the microphone to record.", "Settings") {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
        }
    }

    private fun beginRecording() {
        if (!ready || starting) return
        stopPlayback()
        engine.stopTone()
        starting = true
        s.aligning = -1
        val index = s.selected
        val from = if (s.playhead > 0.05) s.playhead else 0.0
        val song = s.song
        val backing = s.takes.mapIndexedNotNull { i, raw -> if (raw == null || i == index) null else Triple(i, raw, Effects(song.tracks[i])) }
        work.execute {
            val voices = runCatching { backing.map { (i, raw, fx) -> Mixer.Voice(prepare(i, raw, fx, 1.0), 0f, 0f, 0) } }
            main.post {
                starting = false
                if (closed || isFinishing || s.song !== song) return@post
                try {
                    val list = voices.getOrThrow()
                    val pre = min(3.0, from)
                    val settle = RATE / 4
                    countBeats = if (song.countIn && pre < 1) song.beats else 0
                    beatFrames = RATE * 60 / song.bpm
                    leadFrames = settle + countBeats * beatFrames
                    songStartFrame = leadFrames + frames(pre).toLong()
                    val clicks = List(countBeats) { (settle + it * beatFrames) to Dsp.clickSound(RATE, it == 0) }
                    val bar = if (song.click) Dsp.clickBar(RATE, song.bpm.toDouble(), song.beats) else null
                    val m = Mixer(RATE, list, frames(from - pre), metronome = bar, leadFrames = leadFrames, countClicks = clicks)
                    mixer = m
                    mixerVoices = backing.map { it.first }
                    mixerSpeed = 1.0
                    applyMix()
                    val audible = m.voices.any { it.gain > 0 }
                    noEarbuds = audible && !engine.headphonesConnected()
                    val take = engine.record(m, songStartFrame)
                    s.recording = Session.Recording(take, index, from)
                    note = 0.0
                    clippedAt = 0
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    holdBack(true)
                    recPanel.visibility = View.VISIBLE
                    recNote.setTextColor(Palette.voice(index))
                    recPanel.getChildAt(0).background = shape(Palette.CARD, 14, Palette.voice(index), 2)
                    recLyrics.text = song.lyrics
                    recLyricsScroll.visibility = if (song.lyrics.isBlank()) View.GONE else View.VISIBLE
                    recLyricsScroll.scrollTo(0, 0)
                    snack.visibility = View.GONE
                    render()
                    lanesScroll.scrollTo(0, 0)
                    frame()
                } catch (e: Throwable) {
                    Log.e(TAG, "record", e)
                    mixer = null
                    engine.stop()
                    say("Could not open the microphone. Check Sound setup.")
                }
            }
        }
    }

    // While recording, Back stops the take instead of closing the app and losing it.
    private val backStops: Any? by lazy {
        if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { finishRecording() } else null
    }

    private fun holdBack(hold: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        val callback = backStops as android.window.OnBackInvokedCallback
        if (hold) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
    }

    @Deprecated("Only used before Android 13; newer versions use the callback above")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (s.recording != null) finishRecording() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun endRecordingScreen() {
        holdBack(false)
        s.recording = null
        mixer = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recPanel.visibility = View.GONE
    }

    private fun discardRecording() {
        val r = s.recording ?: return
        if (r.stopping) return
        r.take.cancel()
        endRecordingScreen()
        s.playhead = r.from
        render()
        say("Take discarded.")
    }

    internal fun finishRecording() {
        val r = s.recording ?: return
        if (r.stopping) return
        r.stopping = true
        recPhase.text = "Saving…"
        val song = s.song
        val i = r.index
        val old = s.takes[i]
        val oldNudge = song.tracks[i].nudgeMs
        background({
            val sung = r.take.finish()
            if (sung.size < RATE * 3 / 10) null
            else if (r.from == 0.0) sung
            else {
                // keep what came before (and after) the phrase that was just sung
                val base = if (old != null) Dsp.shift(old, frames(oldNudge / 1000.0)) else ShortArray(0)
                Dsp.splice(base, sung, frames(r.from), RATE)
            }
        }, "Could not save that take.") { data ->
            endRecordingScreen()
            s.playhead = r.from
            if (data == null) {
                render()
                say("That was too short, so nothing changed.")
            } else {
                setTake(i, data, 0) {
                    val next = s.takes.indexOfFirst { it == null }
                    if (old == null && next >= 0) select(next)
                    say("${song.tracks[i].name} saved.", "Undo") { s.selected = i; undoTake(i) }
                }
            }
        }
        // if saving failed the screen still has to be released
        work.execute { main.post { if (s.recording === r) { endRecordingScreen(); render() } } }
    }

    // ---------- Frame loop ----------
    private var framePosted = false
    private val onFrame = Choreographer.FrameCallback {
        framePosted = false
        tick()
    }

    private fun frame() {
        if (framePosted || closed) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(onFrame)
    }

    private fun tick() {
        val r = s.recording
        if (r != null) {
            if (!r.stopping) updateRecording(r)
            frame()
            return
        }
        if (!playing) return
        val p = position()
        if (p != null && !restartPending) {
            s.playhead = max(0.0, if (s.loop.on) p else min(p, s.duration()))
            renderTransport()
            refresh()
        }
        frame()
    }

    private var pitchEvery = 0

    private fun updateRecording(r: Session.Recording) {
        val heard = engine.heardFrames()
        val song = s.song
        // pitch detection costs a few milliseconds, so not on every frame
        if (++pitchEvery % 3 == 0) {
            val midi = r.take.pitch()
            if (midi > 0) { note = midi; silentFrames = 0 } else if (++silentFrames > 4) note = 0.0
            if (heard >= songStartFrame) {
                // the mic hears you now; the playhead shows what you are hearing now
                val t = r.from + (heard - songStartFrame).toDouble() / RATE - 0.05
                if (t >= r.from) r.trace.add(Session.Point(t, midi, r.take.level))
            }
        }
        val phase: String
        if (heard < leadFrames) {
            r.pos = r.from
            val left = ceil((leadFrames - heard).toDouble() / beatFrames).toInt()
            phase = if (countBeats > 0) "Count in… ${min(left, countBeats)}" else "Get ready…"
        } else if (heard < songStartFrame) {
            val left = (songStartFrame - heard).toDouble() / RATE
            r.pos = r.from - left
            phase = "Get ready… ${ceil(left).toInt()}"
        } else {
            r.pos = r.from + (heard - songStartFrame).toDouble() / RATE
            phase = "● Recording ${song.tracks[r.index].name}"
        }
        s.playhead = max(0.0, r.pos)
        recPhase.text = phase
        recNote.text = if (note > 0) Dsp.pitchClass(note) else "–"
        meter.show(note, r.take.level)
        val now = android.os.SystemClock.uptimeMillis()
        if (r.take.level > 0.98f) clippedAt = now
        recHint.text = when {
            clippedAt > 0 && now - clippedAt < 1500 -> "Too loud. Back away from the mic a little."
            noEarbuds -> "No earbuds found: the other voices will leak into this take."
            else -> ""
        }
        renderTransport()
        refresh()
        if (r.pos - r.from > 600) finishRecording()
    }
}
