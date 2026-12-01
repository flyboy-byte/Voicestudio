package com.flyboybyte.voicestudio

import java.io.IOException
import java.io.OutputStream

/** MP3 writing with LAME (cpp/mp3.c). Android itself can play MP3 but cannot make it. */
class Mp3(private val out: OutputStream, kbps: Int = 192) : AutoCloseable {
    private var handle: Long
    private var buffer = ByteArray(16384)

    init {
        System.loadLibrary("voicemp3")
        handle = open(RATE, kbps)
        if (handle == 0L) throw IOException("The MP3 encoder would not start")
    }

    /** Takes interleaved 16-bit stereo. */
    fun write(block: ShortArray, frames: Int) {
        // LAME's own worst case: 1.25 bytes a frame plus 7200
        val need = frames * 5 / 4 + 7200
        if (buffer.size < need) buffer = ByteArray(need)
        val n = encode(handle, block, frames, buffer)
        if (n < 0) throw IOException("MP3 encoding failed ($n)")
        out.write(buffer, 0, n)
    }

    fun finish() {
        val n = flush(handle, buffer)
        if (n < 0) throw IOException("MP3 encoding failed ($n)")
        out.write(buffer, 0, n)
    }

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0
    }

    private external fun open(rate: Int, kbps: Int): Long
    private external fun encode(handle: Long, pcm: ShortArray, frames: Int, out: ByteArray): Int
    private external fun flush(handle: Long, out: ByteArray): Int
    private external fun close(handle: Long)
}
