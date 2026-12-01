package com.flyboybyte.voicestudio

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit PCM WAV, streamed so long songs do not need a second copy in memory. */
object Wav {
    fun header(frames: Int, channels: Int, rate: Int): ByteArray {
        val bytes = frames * channels * 2
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
            .putShort((channels * 2).toShort()).putShort(16)
            .put("data".toByteArray()).putInt(bytes).array()
    }

    fun writeSamples(out: OutputStream, x: ShortArray, count: Int = x.size) {
        val buf = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i < count) {
            buf.clear()
            val n = minOf(count - i, buf.capacity() / 2)
            buf.asShortBuffer().put(x, i, n)
            out.write(buf.array(), 0, n * 2)
            i += n
        }
    }

    fun write(out: OutputStream, mono: ShortArray, rate: Int) {
        out.write(header(mono.size, 1, rate))
        writeSamples(out, mono)
    }

    class Audio(val samples: ShortArray, val rate: Int)

    /** Reads a 16-bit PCM WAV and returns its first channel. */
    fun read(input: InputStream, maxBytes: Int = 250 * 1024 * 1024): Audio {
        fun exact(n: Int): ByteBuffer {
            val b = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(b, got, n - got)
                if (r < 0) throw IOException("Cut-off WAV file")
                got += r
            }
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        }
        fun tag(b: ByteBuffer) = String(ByteArray(4).also { b.get(it) })

        val start = exact(12)
        if (tag(start) != "RIFF") throw IOException("Not a WAV file")
        start.int
        if (tag(start) != "WAVE") throw IOException("Not a WAV file")
        var channels = 0
        var rate = 0
        var bits = 0
        while (true) {
            val chunk = exact(8)
            val id = tag(chunk)
            val size = chunk.int
            if (size < 0 || size > maxBytes) throw IOException("WAV file is too large")
            if (id == "data") {
                if (bits != 16 || channels < 1 || rate < 1) throw IOException("Unsupported WAV format")
                val frames = size / (2 * channels)
                val out = ShortArray(frames)
                var done = 0
                while (done < frames) {
                    val n = minOf(frames - done, 4096)
                    val block = exact(n * 2 * channels).asShortBuffer()
                    for (i in 0 until n) out[done + i] = block.get(i * channels)
                    done += n
                }
                return Audio(out, rate)
            }
            val body = exact(size + (size and 1))
            if (id == "fmt " && size >= 16) {
                body.short
                channels = body.short.toInt()
                rate = body.int
                body.int
                body.short
                bits = body.short.toInt()
            }
        }
    }
}
