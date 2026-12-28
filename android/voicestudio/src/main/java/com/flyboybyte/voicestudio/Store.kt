package com.flyboybyte.voicestudio

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** Songs on disk: <root>/<song id>/song.json plus one WAV per take. */
class Store(private val root: File) {
    fun newId(): String = System.currentTimeMillis().toString(36) + Random.nextInt(0, Int.MAX_VALUE).toString(36)

    private fun dir(id: String) = File(root, id)
    private fun take(id: String, file: String) = File(dir(id), file)

    /** Writes through a temporary file so a crash cannot leave half a file behind. */
    private fun replace(target: File, write: (OutputStream) -> Unit) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().buffered().use(write)
        if (!tmp.renameTo(target)) throw IOException("Could not save ${target.name}")
    }

    fun save(song: Song) = saveText(song.id, song.toJson().toString())

    /** For saving on a background thread from text captured on the main one. */
    fun saveText(id: String, json: String) = replace(File(dir(id), "song.json")) { it.write(json.toByteArray()) }

    fun load(id: String): Song? = try {
        Song.fromJson(JSONObject(File(dir(id), "song.json").readText())).also { it.id = id }
    } catch (e: Exception) {
        null
    }

    /** Newest first. */
    fun list(): List<Song> = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }
        .mapNotNull { load(it.name) }.sortedByDescending { it.updated }

    fun delete(id: String) {
        dir(id).deleteRecursively()
    }

    fun writeTake(id: String, file: String, samples: ShortArray, rate: Int) =
        replace(take(id, file)) { Wav.write(it, samples, rate) }

    fun readTake(id: String, file: String, rate: Int): ShortArray? = try {
        take(id, file).inputStream().buffered().use { val a = Wav.read(it); Dsp.resample(a.samples, a.rate, rate) }
    } catch (e: IOException) {
        null
    }

    fun deleteTake(id: String, file: String) {
        take(id, file).delete()
    }

    // ---------- Song files (.voicestudio.zip), shared with the web app ----------
    fun exportSong(song: Song, out: OutputStream) {
        val copy = Song.fromJson(song.toJson())
        val sources = mutableListOf<Pair<String, File>>()
        copy.tracks.forEachIndexed { i, t ->
            val source = t.file?.let { take(song.id, it) }?.takeIf { it.isFile }
            t.prev = null
            t.file = source?.let { "voice$i.wav" }
            if (source != null) sources.add("voice$i.wav" to source)
        }
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("song.json"))
            zip.write(copy.toJson().toString().toByteArray())
            for ((name, file) in sources) {
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
            }
        }
    }

    /** Adds the song in a song file as a new song. Throws if it is not one. */
    fun importSong(input: InputStream, limit: Long = 600L * 1024 * 1024): Song {
        val id = newId()
        val folder = dir(id)
        try {
            folder.mkdirs()
            var total = 0L
            var meta: String? = null
            val found = mutableSetOf<String>()
            ZipInputStream(input.buffered()).use { zip ->
                val buf = ByteArray(65536)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    // only plain names we expect, so an entry can never land outside the song folder
                    val name = entry.name
                    val isMeta = name == "song.json"
                    if (!isMeta && !Regex("^voice\\d\\.wav$").matches(name)) continue
                    val target = File(folder, name)
                    target.outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > limit || (isMeta && target.length() > 1_000_000)) throw IOException("Song file is too large")
                            out.write(buf, 0, n)
                        }
                    }
                    if (isMeta) meta = target.readText() else found.add(name)
                }
            }
            val song = Song.fromJson(JSONObject(meta ?: throw IOException("No song.json")))
            song.id = id
            song.updated = System.currentTimeMillis()
            for (t in song.tracks) {
                t.prev = null
                if (t.file !in found) t.file = null
            }
            save(song)
            return song
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw IOException("That is not a Voice Recorder song file.", e)
        }
    }
}
