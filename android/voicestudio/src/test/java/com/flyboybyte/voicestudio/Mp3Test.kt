package com.flyboybyte.voicestudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sin

/** Runs the real encoder through its Kotlin wrapper. Needs host-mp3.sh; skipped without it. */
class Mp3Test {
    @Test fun encodesStereoMp3() {
        assumeTrue(System.getenv("VOICEMP3_DIR") != null)
        val frames = RATE * 2
        val pcm = ShortArray(frames * 2) { Dsp.toShortSample((0.5 * sin(2 * Math.PI * 220 * (it / 2) / RATE)).toFloat()) }
        val bytes = ByteArrayOutputStream()
        Mp3(bytes).use { encoder ->
            var done = 0
            val block = ShortArray(8192)
            while (done < frames) {
                val n = minOf(4096, frames - done)
                pcm.copyInto(block, 0, done * 2, (done + n) * 2)
                encoder.write(block, n)
                done += n
            }
            encoder.finish()
        }
        val out = bytes.toByteArray()
        // 192 kbit/s for two seconds, starting with an MP3 frame header
        assertTrue("size ${out.size}", out.size in 45_000..52_000)
        assertEquals(0xFF, out[0].toInt() and 0xFF)
        assertEquals(0xE0, out[1].toInt() and 0xE0)
        System.getenv("MP3_OUT")?.let { File(it).writeBytes(out) }
    }
}
