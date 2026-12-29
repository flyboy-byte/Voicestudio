package com.flyboybyte.voicestudio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import com.flyboybyte.shared.PipeWheel
import com.flyboybyte.shared.Updater
import com.flyboybyte.shared.VolumeMeter
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val PICK_AUDIO = 10
private const val PICK_SONG = 11
private const val SAVE_FILE = 12

/** What is waiting for a file picker to come back. */
private object Pending {
    var importInto = 0
    var saveFrom: String? = null
}

private fun EditText.onText(change: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
    override fun afterTextChanged(s: Editable) = change(s.toString())
})

private fun MainActivity.open(heading: String, vararg views: View?) {
    sheet.setOnDismissListener(null)
    sheet.fill(heading, *views)
}

private fun MainActivity.confirm(message: String, yes: String, run: () -> Unit) {
    AlertDialog.Builder(this).setMessage(message).setPositiveButton(yes) { _, _ -> run() }.setNegativeButton("Cancel", null).show()
}

private fun MainActivity.changed() {
    save()
    render()
}

// ---------- Song settings ----------
/** A chromatic pitch pipe: thirteen keys, C4 to C5. */
fun MainActivity.pitchSheet() {
    val prefs = getPreferences(android.content.Context.MODE_PRIVATE)
    val bottom = 60
    // a song from before may hold a note outside the keys: bring it into range
    if (s.song.keyNote !in bottom..bottom + 12) s.song.keyNote = bottom + Math.floorMod(s.song.keyNote, 12)
    fun hold() = prefs.getString("pipeMode", "hold") == "hold"
    var sounding = -1

    fun draw() {
        val wheel = PipeWheel(this).apply {
            low = bottom
            chosen = s.song.keyNote
            hint = if (hold()) "Hold a key" else "Tap a key"
            sounding = sounding.takeIf { !hold() } ?: -1
        }
        wheel.onDown = { m ->
            if (!hold() && m == sounding) {
                engine.stopTone()
                sounding = -1
            } else {
                engine.playTone(m, true)
                sounding = m
                s.song.keyNote = m
                wheel.chosen = m
                changed()
            }
            wheel.sounding = sounding
        }
        wheel.onUp = {
            if (hold()) {
                engine.stopTone()
                sounding = -1
                wheel.sounding = -1
            }
        }
        open(
            "Pitch pipe",
            heading("Phone volume"),
            VolumeMeter(this),
            wheel,
            choice(listOf("hold" to "Play while I hold", "keep" to "Keep sounding"), if (hold()) "hold" else "keep", 2) { mode ->
                prefs.edit().putString("pipeMode", mode).apply()
                engine.stopTone()
                sounding = -1
                draw()
            },
            if (hold()) null else button("Stop the note") { engine.stopTone(); sounding = -1; draw() },
            note("The chosen note is marked in the Notes view. Turn the volume up before you play."),
        )
        sheet.setOnDismissListener { engine.stopTone() }
    }
    draw()
}

fun MainActivity.tempoSheet() {
    fun set() {
        changed()
        restart()
    }
    val taps = ArrayList<Long>()
    fun draw() {
        val song = s.song
        open(
            "Tempo",
            slider("Tempo", 40, 220, song.bpm, { "$it bpm" }) { song.bpm = it; set() },
            button("Tap the beat") {
                val now = SystemClock.uptimeMillis()
                taps.removeAll { now - it > 3000 }
                taps.add(now)
                while (taps.size > 6) taps.removeAt(0)
                if (taps.size >= 3) {
                    song.bpm = (60000.0 * (taps.size - 1) / (now - taps[0])).roundToInt().coerceIn(40, 220)
                    set()
                    draw()
                }
            },
            heading("Beats in a bar"),
            choice(listOf(2 to "2", 3 to "3", 4 to "4", 6 to "6"), song.beats, 4) { song.beats = it; set() },
            check("Count me in before recording", song.countIn) { song.countIn = it; set() },
            check("Metronome while playing and recording", song.click) { song.click = it; set() },
            note("The metronome is only in your ears. It is never part of the export."),
        )
    }
    draw()
}

fun MainActivity.reverbSheet() = open(
    "Reverb",
    slider("Room", 0, 100, (s.song.reverb * 100).roundToInt(), { "$it%" }) { s.song.reverb = it / 100.0; applyMix(); changed() },
    note("Adds the sound of a hall to the whole mix, in playback and in exports."),
)

fun MainActivity.speedSheet() = open(
    "Practice speed",
    choice(listOf(0.5, 0.6, 0.7, 0.8, 0.9, 1.0).map { it to "${(it * 100).roundToInt()}%" }, s.speed, 3) {
        s.speed = it
        render()
        restart()
    },
    note("Slows playback without changing the pitch. Recording and export always use full speed."),
)

fun MainActivity.loopSheet() {
    val loop = s.loop
    fun apply() {
        render()
        restart()
        loopSheet()
    }

    fun mark(start: Boolean) {
        val at = s.playhead
        if (start) {
            loop.a = at
            if (loop.b == null || loop.b!! - at < 0.5) loop.b = max(s.duration(), at + 2)
        } else {
            loop.b = at
            if (loop.a == null || at - loop.a!! < 0.5) loop.a = 0.0
        }
        loop.on = loop.b!! - loop.a!! >= 0.5
        apply()
    }
    val a = loop.a
    open(
        "Loop a section",
        note("Move the playhead to a spot, then mark it. Playback repeats between the two marks."),
        text(if (a == null) "No loop yet" else "${formatTime(a)} – ${formatTime(loop.b!!)}", 30f, bold = true).apply { gravity = android.view.Gravity.CENTER },
        row(button("Start here (${formatTime(s.playhead)})") { mark(true) }, button("End here (${formatTime(s.playhead)})") { mark(false) }),
        if (a == null) null else row(
            button(if (loop.on) "Turn loop off" else "Turn loop on", if (loop.on) Style.ON else Style.PLAIN) { loop.on = !loop.on; apply() },
            button("Clear") { s.loop = Session.Loop(); sheet.dismiss(); render(); restart() },
        ),
    )
}

fun MainActivity.lyricsSheet() = open(
    "Lyrics and notes",
    field(s.song.lyrics, "Words, breaths, reminders. Shown while you record.", multiline = true).apply {
        onText { s.song.lyrics = it.take(20000); save() }
    },
)

// ---------- Sound setup ----------
private fun deviceName(d: AudioDeviceInfo): String {
    val kind = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone mic"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth headset mic"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        else -> "Other"
    }
    val product = d.productName?.toString().orEmpty()
    // tells two built-in mics apart (Android 9 and later)
    val address = if (android.os.Build.VERSION.SDK_INT >= 28 && d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) d.address else ""
    return listOf(kind, if (kind.startsWith("Phone") || kind == "Earpiece") address else product).filter { it.isNotBlank() }.joinToString(" · ")
}

fun MainActivity.setupSheet() {
    if (s.recording != null) return
    stopPlayback()
    renderTransport()
    fun picker(inputs: Boolean, current: Int, pick: (Int) -> Unit): View {
        val list = engine.devices(inputs)
        return spinner(listOf("Automatic") + list.map(::deviceName), list.indexOfFirst { it.id == current } + 1) {
            pick(if (it == 0) 0 else list[it - 1].id)
            setupSheet()
        }
    }
    var busy = false
    val measure = button("Measure with clicks", Style.PRIMARY) {}
    measure.setOnClickListener {
        if (busy) return@setOnClickListener
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return@setOnClickListener
        }
        busy = true
        measure.text = "Listening…"
        sheet.setCancelable(false)
        engine.stopTone()
        work.execute {
            val result = runCatching { engine.calibrate() }
            main.post {
                sheet.setCancelable(true)
                if (!sheet.isShowing) return@post
                sheet.dismiss()
                val ms = result.getOrNull()
                say(
                    when {
                        result.isFailure -> "Could not open the microphone."
                        ms == null -> "Could not hear the clicks. Turn the volume up and hold an earbud to the mic."
                        else -> "Measured ${if (ms >= 0) "+" else ""}$ms ms. Takes will line up using this."
                    },
                )
            }
        }
    }
    open(
        "Sound setup",
        heading("Microphone"),
        picker(true, engine.micId) { engine.micId = it },
        heading("Play through"),
        picker(false, engine.outputId) { engine.outputId = it },
        heading("Sync: lining your recording up with the playback"),
        note("Your phone's own timing is used automatically. If takes still drift, hold an earbud against the mic, turn the volume up and measure."),
        measure,
        slider(if (engine.syncMeasured) "Extra delay (set)" else "Extra delay", -250, 600, engine.syncMs.coerceIn(-250, 600), { "$it ms" }) { engine.syncMs = it },
        button("Back to automatic") { engine.clearSync(); setupSheet() },
        note("If new takes sound late, raise the delay; if early, lower it. Bluetooth mics sound thin, so compare a short test."),
    )
}

// ---------- One voice ----------
fun MainActivity.voiceSheet(i: Int) {
    if (s.recording != null) return
    val t = s.song.tracks.getOrNull(i) ?: return
    val name = field(t.name, "Track name").apply {
        onText { if (it.isNotBlank()) { t.name = it.trim().take(30); changed() } }
    }
    fun live() {
        applyMix()
        changed()
    }
    val nudgeOut = text("${t.nudgeMs} ms", 30f, bold = true).apply { gravity = android.view.Gravity.CENTER }
    fun nudge(by: Int?) {
        t.nudgeMs = if (by == null) 0 else (t.nudgeMs + by).coerceIn(-10000, 600000)
        nudgeOut.text = "${t.nudgeMs} ms"
        applyMix()
        save()
        refresh()
    }
    fun effects() {
        save()
        effectsChanged(i)
    }
    val db = { v: Int -> (if (v > 0) "+" else "") + "$v dB" }
    // sliders report every step; wait for a pause before processing the whole take
    var queued: Runnable? = null
    fun effectsSoon() {
        queued?.let(main::removeCallbacks)
        queued = Runnable { effects() }.also { main.postDelayed(it, 250) }
    }
    val take = s.takes[i]
    open(
        t.name,
        name,
        slider("Volume", 0, 150, (t.volume * 100).roundToInt(), { "$it%" }) { t.volume = it / 100.0; live() },
        slider("Left / right", -20, 20, (t.pan * 20).roundToInt(), { if (it == 0) "Centre" else if (it < 0) "Left ${abs(it) * 5}" else "Right ${it * 5}" }) { t.pan = it / 20.0; live() },
        heading("Timing (minus is earlier, plus is later)"),
        nudgeOut,
        row(button("−10") { nudge(-10) }, button("−1") { nudge(-1) }, button("+1") { nudge(1) }, button("+10") { nudge(10) }, button("Reset") { nudge(null) }, gap = 4),
        if (take == null) null else button("Line up by dragging") { s.aligning = i; s.notesView = false; sheet.dismiss(); render() },
        heading("Clean up and tone"),
        check("Cut low rumble", t.lowCut) { t.lowCut = it; effects() },
        check("Hush the gaps (noise gate)", t.gate) { t.gate = it; effects() },
        slider("Bass", -12, 12, t.bassDb.roundToInt(), db) { t.bassDb = it.toDouble(); effectsSoon() },
        slider("Treble", -12, 12, t.trebleDb.roundToInt(), db) { t.trebleDb = it.toDouble(); effectsSoon() },
        heading("Take"),
        row(
            button("Import audio") { pickAudio(i) },
            if (t.prev == null) null else button("Undo last change") { undoTake(i) { voiceSheet(i) } },
        ),
        if (take == null) null else row(
            button("Share this track") { exportVoice(i) },
            button("Delete take", Style.DANGER) { setTake(i, null, 0) { sheet.dismiss(); say("Take deleted.", "Undo") { undoTake(i) } } },
        ),
        if (s.song.tracks.size <= 1) null else button("Remove this track", Style.DANGER) {
            if (t.file == null && t.prev?.file == null) { sheet.dismiss(); removeVoice(i) }
            else confirm("Remove ${t.name} and its recording? This cannot be undone.", "Remove") { sheet.dismiss(); removeVoice(i) }
        },
    )
}

// ---------- Import ----------
private fun MainActivity.pick(code: Int, type: String) {
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type), code)
    } catch (e: Exception) {
        say("No file picker is available.")
    }
}

private fun MainActivity.pickAudio(voice: Int) {
    Pending.importInto = voice
    pick(PICK_AUDIO, "audio/*")
}

private fun MainActivity.importAudio(uri: Uri) {
    val i = Pending.importInto
    say("Reading the audio…")
    background({ Codec.decode(this, uri) }, "That file could not be read as audio.") { audio ->
        if (i >= s.song.tracks.size) return@background
        fun use(data: ShortArray) = setTake(i, data, 0) {
            sheet.dismiss()
            say("Imported into ${s.song.tracks[i].name}.", "Undo") { undoTake(i) }
        }
        val c = audio.channels
        if (c.size < 2) use(c[0]) else open(
            "Which side?",
            note("Learning tracks often put one part on one side. Choose what to keep."),
            row(
                button("Left only") { use(c[0]) },
                button("Right only") { use(c[1]) },
                button("Both", Style.PRIMARY) { use(ShortArray(c[0].size) { ((c[0][it] + c[1][it]) / 2).toShort() }) },
            ),
        )
    }
}

// ---------- Export ----------
private fun fileSafe(name: String) = name.replace(Regex("[^\\p{L}\\p{N} _-]+"), "").trim().take(60).ifEmpty { "song" }

private class Snapshot(val name: String, val reverb: Float, val tracks: List<Track>, val takes: List<ShortArray?>)

private fun MainActivity.snapshot(): Snapshot {
    val copy = Song.fromJson(s.song.toJson())
    return Snapshot(copy.name, copy.reverb.toFloat(), copy.tracks, s.takes.toList())
}

private fun Snapshot.cleaned(i: Int): ShortArray {
    val t = tracks[i]
    return Dsp.applyEffects(takes[i]!!, RATE, t.lowCut, t.gate, t.bassDb, t.trebleDb)
}

private fun Snapshot.offset(i: Int) = (tracks[i].nudgeMs / 1000.0 * RATE).roundToInt()

private fun emptyFolder(folder: File) = folder.listFiles()?.forEach { it.delete() }

/** Writes the chosen export into the share folder. Call on the work thread. */
private fun MainActivity.build(snap: Snapshot, kind: String, mine: Int, format: String): File {
    val folder = ShareProvider.folder(this)
    emptyFolder(folder)
    if (kind == "stems") {
        val file = File(folder, "${fileSafe(snap.name)} - tracks.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            snap.takes.forEachIndexed { i, take ->
                if (take == null) return@forEachIndexed
                val one = File(cacheDir, "voice.$format")
                Codec.write(Codec.voice(Dsp.shift(snap.cleaned(i), snap.offset(i))), format, one)
                zip.putNextEntry(ZipEntry("${i + 1} ${fileSafe(snap.tracks[i].name)}.$format"))
                one.inputStream().use { it.copyTo(zip) }
                one.delete()
            }
        }
        return file
    }
    val on = Dsp.audible(snap.tracks)
    val learn = if (kind == "mix") null else Dsp.learningParts(snap.tracks.size, mine, kind)
    val voices = snap.tracks.indices.mapNotNull { i ->
        if (snap.takes[i] == null) return@mapNotNull null
        val volume = snap.tracks[i].volume.toFloat()
        val gain = if (learn != null) volume * learn[i].gain else if (on[i]) volume else 0f
        if (gain <= 0) null else Mixer.Voice(snap.cleaned(i), gain, learn?.get(i)?.pan ?: snap.tracks[i].pan.toFloat(), snap.offset(i))
    }
    if (voices.isEmpty()) throw IOException("Nothing audible")
    val mixer = Mixer(RATE, voices, 0)
    mixer.reverb = snap.reverb
    val part = fileSafe(snap.tracks[mine].name)
    val label = when (kind) {
        "split" -> " - $part left"
        "loud" -> " - $part louder"
        "without" -> " - without $part"
        else -> ""
    }
    val file = File(folder, "${fileSafe(snap.name)}$label.$format")
    Codec.write(Codec.mix(mixer), format, file)
    return file
}

private fun MainActivity.shareFile(file: File) {
    val uri = ShareProvider.uri(this, file)
    val send = Intent(Intent.ACTION_SEND)
        .setType(contentResolver.getType(uri))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    startActivity(Intent.createChooser(send, file.name))
}

private fun MainActivity.saveAs(file: File) {
    Pending.saveFrom = file.path
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType(contentResolver.getType(ShareProvider.uri(this, file)))
        .putExtra(Intent.EXTRA_TITLE, file.name)
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, SAVE_FILE)
    } catch (e: Exception) {
        say("No file picker is available.")
    }
}

private fun MainActivity.exportVoice(i: Int) {
    val snap = snapshot()
    say("Preparing…")
    background({
        val folder = ShareProvider.folder(this)
        emptyFolder(folder)
        File(folder, "${fileSafe(snap.name)} - ${fileSafe(snap.tracks[i].name)}.mp3").also {
            Codec.write(Codec.voice(Dsp.shift(snap.cleaned(i), snap.offset(i))), "mp3", it)
        }
    }, "Could not export that track.") { sheet.dismiss(); shareFile(it) }
}

/** The format picked last time. */
private var exportFormat = "mp3"

fun MainActivity.exportSheet() {
    if (s.recording != null) return
    if (s.takes.all { it == null }) {
        say("Record something first.")
        return
    }
    var kind = "mix"
    var mine = s.selected
    val who = spinner(s.song.tracks.map { "My part: ${it.name}" }, mine) { mine = it }.apply { visibility = View.GONE }
    fun run(then: MainActivity.(File) -> Unit) {
        val snap = snapshot()
        val k = kind
        val m = mine
        val format = exportFormat
        sheet.dismiss()
        say("Preparing…")
        background({ build(snap, k, m, format) }, "Nothing to export. Check mute and solo, and free space.") { then(it) }
    }
    open(
        "Export",
        choice(listOf("mix" to "Full mix", "split" to "My part left", "loud" to "My part louder", "without" to "Without my part", "stems" to "Each track"), kind, 2) {
            kind = it
            who.visibility = if (it == "mix" || it == "stems") View.GONE else View.VISIBLE
        },
        who,
        heading("Format"),
        choice(listOf("mp3" to "MP3", "m4a" to "M4A", "wav" to "WAV"), exportFormat, 3) { exportFormat = it },
        note("MP3 plays everywhere. WAV is lossless and large. The “my part” choices make practice tracks for learning a part."),
        row(button("Share", Style.PRIMARY) { run { shareFile(it) } }, button("Save to…") { run { saveAs(it) } }),
    )
}

// ---------- Songs ----------
private fun MainActivity.songFile(then: MainActivity.(File) -> Unit) {
    flush()
    val song = Song.fromJson(s.song.toJson()).also { it.id = s.song.id }
    sheet.dismiss()
    disk.execute {
        val result = runCatching {
            val folder = ShareProvider.folder(this)
            emptyFolder(folder)
            File(folder, "${fileSafe(song.name)}.voicestudio.zip").also { f -> f.outputStream().buffered().use { store.exportSong(song, it) } }
        }
        main.post { result.onSuccess { then(it) }.onFailure { say("Could not make the song file.") } }
    }
}

fun MainActivity.songsSheet() {
    if (s.recording != null) return
    flush()
    disk.execute {
        val all = store.list()
        main.post { if (!isFinishing && !isDestroyed) showSongs(all) }
    }
}

private fun MainActivity.showSongs(all: List<Song>) {
    val name = field(s.song.name, "Song name").apply {
        onText { if (it.isNotBlank()) { s.song.name = it.trim().take(80); changed() } }
    }
    val rows = all.map { song ->
        val current = song.id == s.song.id
        android.widget.LinearLayout(this).apply {
            addView(button(if (current) s.song.name else song.name, if (current) Style.ON else Style.PLAIN) {
                sheet.dismiss()
                if (!current) openSong { store.load(song.id) ?: throw IOException("That song could not be read.") }
            }.oneLine(), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Delete", Style.DANGER) {
                confirm("Delete “${song.name}” and its recordings? This cannot be undone.", "Delete") {
                    if (current) {
                        sheet.dismiss()
                        discardChanges()
                        openSong {
                            store.delete(song.id)
                            store.list().firstOrNull() ?: createSong(emptyList())
                        }
                    } else disk.execute { store.delete(song.id); main.post { songsSheet() } }
                }
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
    }
    open(
        "Songs",
        heading("This song’s name"),
        name,
        row(button("New song", Style.PRIMARY) { sheet.dismiss(); openSong { createSong(store.list()) } }, button("Open song file") { pick(PICK_SONG, "*/*") }),
        row(button("Save song file") { songFile { saveAs(it) } }, button("Share song file") { songFile { shareFile(it) } }),
        heading("On this phone"),
        *rows.toTypedArray(),
        note("A song file moves a song to another device, including the web version."),
    )
}

fun MainActivity.menuSheet() = open(
    "Menu",
    button("Songs") { songsSheet() },
    button("Sound setup") { setupSheet() },
    button("How it works") { helpSheet() },
    button("Updates") { updatesSheet() },
)

fun MainActivity.updatesSheet(found: Updater.Found? = null) {
    val status = when (found) {
        null -> "You have version ${updater.version}."
        is Updater.Found.UpToDate -> "You have the newest version, ${updater.version}."
        is Updater.Found.Failed -> "Could not check: ${found.reason}"
        is Updater.Found.Newer -> "Version ${found.update.version} is out. You have ${updater.version}. See the top of the screen."
    }
    open(
        "Updates",
        note(status),
        button("Check now") {
            open("Updates", note("Checking…"))
            updater.skipped = ""
            updater.check { updatesSheet(it) }
        },
        check("Look for updates when the app opens", updater.auto) { updater.auto = it },
        note("Updates come from this app's releases on GitHub. Nothing else is sent. Android asks before it installs."),
    )
}

fun MainActivity.helpSheet() = open(
    "How it works",
    note("1. Put on earbuds. Get your starting note from the pitch pipe."),
    note("2. Choose a track and press the red button. Record, then press Stop. Your next track plays over the ones you have."),
    note("3. Move the playhead and press the red button to redo just one section."),
    note("4. Balance the tracks with M, S and ⋯, then Export."),
    note("If parts drift apart, open Sound setup and measure the delay once."),
    note("Your songs never leave your phone. There are no accounts. The only thing the app does online is look for updates on GitHub, and you can turn that off in Menu, Updates."),
    note("MP3 export uses the LAME encoder (lame.sourceforge.net), under the LGPL."),
)

// ---------- Results from other screens ----------
fun MainActivity.handleResult(request: Int, result: Int, data: Intent?) {
    val uri = data?.data
    if (result != Activity.RESULT_OK || uri == null) return
    when (request) {
        PICK_AUDIO -> importAudio(uri)
        PICK_SONG -> {
            sheet.dismiss()
            openSong { contentResolver.openInputStream(uri)?.use { store.importSong(it) } ?: throw IOException("Could not open that file.") }
        }
        SAVE_FILE -> {
            val from = Pending.saveFrom?.let(::File) ?: return
            disk.execute {
                val ok = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { out -> from.inputStream().use { it.copyTo(out) } } }.isSuccess
                main.post { say(if (ok) "Saved ${from.name}" else "Could not save the file.") }
            }
        }
    }
}

fun saveFiles(state: Bundle) {
    state.putInt("importInto", Pending.importInto)
    state.putString("saveFrom", Pending.saveFrom)
}

fun restoreFiles(state: Bundle?) {
    if (state == null) return
    Pending.importInto = state.getInt("importInto")
    Pending.saveFrom = state.getString("saveFrom")
}
