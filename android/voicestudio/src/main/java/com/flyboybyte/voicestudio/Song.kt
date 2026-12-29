package com.flyboybyte.voicestudio

import org.json.JSONArray
import org.json.JSONObject

/** The song model, saved as song.json. Same shape as the web app, so song files move between them. */
class Previous(val file: String?, val nudgeMs: Int)

class Track(var name: String) {
    var volume = 1.0
    var pan = 0.0
    var muted = false
    var solo = false
    var nudgeMs = 0
    var lowCut = false
    var gate = false
    var bassDb = 0.0
    var trebleDb = 0.0
    var file: String? = null
    var prev: Previous? = null

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("volume", volume).put("pan", pan).put("muted", muted).put("solo", solo)
        .put("nudgeMs", nudgeMs).put("lowCut", lowCut).put("gate", gate)
        .put("bassDb", bassDb).put("trebleDb", trebleDb).put("file", file ?: JSONObject.NULL)
        .put("prev", prev?.let { JSONObject().put("file", it.file ?: JSONObject.NULL).put("nudgeMs", it.nudgeMs) } ?: JSONObject.NULL)
}

class Song(var id: String) {
    var name = "My song"
    var updated = 0L
    var bpm = 90
    var beats = 4
    var countIn = true
    var click = false
    var keyNote = 60
    var reverb = 0.15
    var lyrics = ""
    var tracks = DEFAULT_NAMES.map { Track(it) }.toMutableList()

    fun toJson(): JSONObject = JSONObject()
        .put("format", "voicestudio").put("version", 1).put("id", id).put("name", name).put("updated", updated)
        .put("bpm", bpm).put("beats", beats).put("countIn", countIn).put("click", click).put("keyNote", keyNote)
        .put("reverb", reverb).put("lyrics", lyrics).put("tracks", JSONArray(tracks.map { it.toJson() }))

    companion object {
        val DEFAULT_NAMES = listOf("Track 1", "Track 2", "Track 3", "Track 4")
        const val MAX_TRACKS = 8
        private val SAFE_FILE = Regex("^[\\w.-]{1,60}$")

        /** Fills in anything missing and clamps anything out of range, so an opened file cannot break the app. */
        fun fromJson(r: JSONObject): Song {
            fun JSONObject.num(key: String, d: Double, lo: Double, hi: Double): Double {
                val v = opt(key)
                return if (v is Number && v.toDouble().isFinite()) v.toDouble().coerceIn(lo, hi) else d
            }
            fun JSONObject.int(key: String, d: Int, lo: Int, hi: Int) = Math.round(num(key, d.toDouble(), lo.toDouble(), hi.toDouble())).toInt()
            fun JSONObject.text(key: String, d: String, max: Int): String {
                val v = opt(key)
                return if (v is String && v.isNotBlank()) v.take(max) else d
            }
            fun JSONObject.flag(key: String, d: Boolean) = opt(key) as? Boolean ?: d
            fun JSONObject.file(key: String): String? {
                val v = opt(key) as? String ?: return null
                return v.takeIf { SAFE_FILE.matches(it) && it != "." && it != ".." && it != "song.json" }
            }

            val song = Song(r.text("id", "", 60))
            song.name = r.text("name", "My song", 80)
            song.updated = r.num("updated", 0.0, 0.0, 1e15).toLong()
            song.bpm = r.int("bpm", 90, 40, 220)
            song.beats = r.int("beats", 4, 1, 12)
            song.countIn = r.flag("countIn", true)
            song.click = r.flag("click", false)
            song.keyNote = r.int("keyNote", 60, 36, 84)
            song.reverb = r.num("reverb", 0.15, 0.0, 1.0)
            song.lyrics = (r.opt("lyrics") as? String ?: "").take(20000)
            val list = r.optJSONArray("tracks")
            if (list != null && list.length() > 0) {
                song.tracks = (0 until minOf(list.length(), MAX_TRACKS)).map { i ->
                    val s = list.optJSONObject(i) ?: JSONObject()
                    Track(s.text("name", DEFAULT_NAMES.getOrElse(i) { "Track ${i + 1}" }, 30)).apply {
                        volume = s.num("volume", 1.0, 0.0, 1.5)
                        pan = s.num("pan", 0.0, -1.0, 1.0)
                        muted = s.flag("muted", false)
                        solo = s.flag("solo", false)
                        nudgeMs = s.int("nudgeMs", 0, -10000, 600000)
                        lowCut = s.flag("lowCut", false)
                        gate = s.flag("gate", false)
                        bassDb = s.num("bassDb", 0.0, -12.0, 12.0)
                        trebleDb = s.num("trebleDb", 0.0, -12.0, 12.0)
                        file = s.file("file")
                        prev = s.optJSONObject("prev")?.let { Previous(it.file("file"), it.int("nudgeMs", 0, -10000, 600000)) }
                    }
                }.toMutableList()
            }
            return song
        }
    }
}
