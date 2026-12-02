package com.flyboybyte.voicestudio

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

private const val RATE = 48000

private fun sine(hz: Double, seconds: Double, amp: Double = 0.5) =
    ShortArray((RATE * seconds).toInt()) { Dsp.toShortSample((amp * sin(2 * Math.PI * hz * it / RATE)).toFloat()) }

private fun rms(x: ShortArray, from: Int = 0, to: Int = x.size): Double {
    var s = 0.0
    for (i in from until to) s += (x[i] / 32768.0) * (x[i] / 32768.0)
    return sqrt(s / (to - from))
}

class CoreTest {
    @Test fun wavRoundTrip() {
        val x = sine(220.0, 0.1)
        val bytes = ByteArrayOutputStream().also { Wav.write(it, x, RATE) }.toByteArray()
        val got = Wav.read(ByteArrayInputStream(bytes))
        assertEquals(RATE, got.rate)
        assertArrayEquals(x, got.samples)
    }

    @Test fun pitchFromBassToSoprano() {
        for (midi in listOf(40, 48, 57, 69, 79)) {
            val x = sine(Dsp.midiToHz(midi.toDouble()), 0.2)
            assertEquals(midi.toDouble(), Dsp.detectPitch(x, x.size, RATE), 0.15)
        }
        assertEquals(0.0, Dsp.detectPitch(ShortArray(RATE / 5), RATE / 5, RATE), 0.0)
        assertEquals("C4", Dsp.noteName(60.0))
        val track = Dsp.pitchTrack(sine(220.0, 1.0), RATE)
        assertEquals(40, track.size)
        assertEquals(57f, track[20], 0.1f)
    }

    @Test fun slowingDownKeepsPitch() {
        val y = Dsp.timeStretch(sine(220.0, 1.0), 0.5, RATE)
        assertEquals(RATE * 2, y.size)
        assertEquals(57.0, Dsp.detectPitch(y, RATE, RATE), 0.2)
        assertEquals(rms(sine(220.0, 0.5)), rms(y, RATE / 2, RATE), 0.06)
    }

    @Test fun calibrationMeasuresDelay() {
        val signal = Dsp.calibrationSignal(RATE)
        val rec = ShortArray(RATE * 4) { Dsp.toShortSample(sin(it * 12.9898).toFloat() * 0.002f) }
        val delay = (RATE * 0.1873).toInt()
        for (i in signal.indices) rec[i + delay] = Dsp.toShortSample(signal[i] * 0.05f + sin(i * 12.9898).toFloat() * 0.002f)
        val got = Dsp.findDelay(rec, RATE, 0.0, 600.0)!!
        assertEquals(187.3, got.ms, 1.0)
        assertNull(Dsp.findDelay(sine(300.0, 4.0), RATE, 0.0, 600.0))
    }

    @Test fun inputAlignsWithWhatWasHeard() {
        // output frame 96000 was heard at t=2.0 s + 80 ms; the mic captured frame 0 at t=0
        val output = Dsp.Stamp(0, 80_000_000)
        val input = Dsp.Stamp(0, 0)
        assertEquals(96000L + 3840L, Dsp.alignedInputFrame(output, input, 96000, RATE))
    }

    @Test fun spliceKeepsSurroundings() {
        val old = ShortArray(RATE) { 1000 }
        val y = Dsp.splice(old, ShortArray(RATE / 4) { -1000 }, RATE / 2, RATE)
        assertEquals(RATE, y.size)
        assertEquals(1000, y[100].toInt())
        assertEquals(-1000, y[RATE / 2 + 2000].toInt())
        assertEquals(1000, y[RATE - 1].toInt())
        assertEquals(RATE + 10, Dsp.shift(old, 10).size)
        assertEquals(RATE - 10, Dsp.shift(old, -10).size)
    }

    @Test fun cleanupEffects() {
        val low = Dsp.toShort(Dsp.highPass(Dsp.toFloat(sine(25.0, 1.0)), RATE, 70.0))
        assertTrue(rms(low) < rms(sine(25.0, 1.0)) * 0.2)
        val dull = Dsp.applyEffects(sine(8000.0, 0.5), RATE, false, false, 0.0, -12.0)
        assertTrue(rms(dull) < rms(sine(8000.0, 0.5)) * 0.4)
        val x = sine(220.0, 0.5)
        assertSame(x, Dsp.applyEffects(x, RATE, false, false, 0.0, 0.0))
    }

    private fun render(mixer: Mixer, frames: Int, block: Int = 256): FloatArray {
        val out = FloatArray(frames * 2)
        val buf = FloatArray(block * 2)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            mixer.render(buf, n)
            buf.copyInto(out, done * 2, 0, n * 2)
            done += n
        }
        return out
    }

    @Test fun mixerHonoursPanOffsetAndEnd() {
        val data = ShortArray(100) { 16384 }
        val mixer = Mixer(RATE, listOf(Mixer.Voice(data, 1f, -1f, 10)), 0)
        assertEquals(110, mixer.end)
        val out = render(mixer, 120, 32)
        assertEquals(0f, out[5 * 2], 0f)
        assertEquals(0.4f, out[50 * 2], 1e-3f)
        assertTrue(abs(out[50 * 2 + 1]) < 1e-6f)
        assertTrue(mixer.finished)
    }

    @Test fun mixerLoopsAndCountsIn() {
        val data = ShortArray(1000) { (it * 10).toShort() }
        val mixer = Mixer(RATE, listOf(Mixer.Voice(data, 1f, -1f, 0)), 0, loopStart = 100, loopEnd = 200, leadFrames = 50)
        assertEquals(100, mixer.startFrame)
        val out = render(mixer, 260, 64)
        assertEquals(0f, out[10 * 2], 0f)
        assertEquals(out[50 * 2], out[150 * 2], 1e-6f)
        assertEquals(100, mixer.songFrame(0))
        assertEquals(110, mixer.songFrame(160))
    }

    @Test fun reverbRingsOn() {
        val mixer = Mixer(RATE, listOf(Mixer.Voice(ShortArray(100) { 20000 }, 1f, 0f, 0)), 0)
        mixer.reverb = 1f
        val out = render(mixer, 20000)
        assertTrue((4000 until 20000).any { abs(out[it]) > 1e-4f })
    }

    @Test fun songDataIsClamped() {
        val s = Song.fromJson(JSONObject("""{"bpm":9999,"tracks":[{"file":"../x","volume":"loud"}]}"""))
        assertEquals(220, s.bpm)
        assertNull(s.tracks[0].file)
        assertEquals(1.0, s.tracks[0].volume, 0.0)
        assertEquals(4, Song.fromJson(JSONObject()).tracks.size)
    }

    @Test fun songFileRoundTripAndHostileNames() {
        val root = createTempDir()
        try {
            val store = Store(root)
            val song = Song(store.newId()).apply { name = "Round trip"; tracks[1].file = "tabc.wav" }
            store.writeTake(song.id, "tabc.wav", sine(220.0, 0.2), RATE)
            store.save(song)
            val bytes = ByteArrayOutputStream().also { store.exportSong(song, it) }.toByteArray()
            val back = store.importSong(ByteArrayInputStream(bytes))
            assertEquals("Round trip", back.name)
            assertEquals("voice1.wav", back.tracks[1].file)
            assertArrayEquals(sine(220.0, 0.2), store.readTake(back.id, "voice1.wav", RATE))
            assertEquals(2, store.list().size)

            val bad = ByteArrayOutputStream()
            ZipOutputStream(bad).use { z ->
                z.putNextEntry(ZipEntry("../escape.txt")); z.write(1)
                z.putNextEntry(ZipEntry("song.json")); z.write("{}".toByteArray())
            }
            store.importSong(ByteArrayInputStream(bad.toByteArray()))
            assertTrue(!File(root, "escape.txt").exists())
            assertTrue(runCatching { store.importSong(ByteArrayInputStream("junk".toByteArray())) }.isFailure)
            assertEquals(3, store.list().size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun readsASongFileWrittenByTheWebApp() {
        // set by the CI job (and by hand) to check the two apps stay compatible
        val path = System.getenv("WEB_SONG_FILE") ?: return
        val root = createTempDir()
        try {
            val store = Store(root)
            val song = File(path).inputStream().use { store.importSong(it) }
            val takes = song.tracks.mapNotNull { t -> t.file?.let { store.readTake(song.id, it, RATE) } }
            assertTrue(takes.isNotEmpty() && takes.all { it.isNotEmpty() })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createTempDir(): File = Files.createTempDirectory("voicestudio").toFile()
}
