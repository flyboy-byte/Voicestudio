package com.flyboybyte.pitchpipe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.flyboybyte.shared.PipeWheel
import com.flyboybyte.shared.Tone
import com.flyboybyte.shared.Updater
import com.flyboybyte.shared.VolumeMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-night-xhdpi")
class ScreenTest {
    // tests must not reach GitHub
    @org.junit.Before
    fun noNetwork() {
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("updater", 0).edit().putBoolean("auto", false).commit()
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun shoot(view: View, name: String) {
        val folder = System.getenv("SCREENSHOT_DIR") ?: return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
    }

    /** Where key k sits on the wheel, the same way the wheel places it. */
    private fun center(w: PipeWheel, k: Int): Pair<Float, Float> {
        val size = min(w.width, w.height).toFloat()
        val a = Math.PI / 2 + (k + 0.5) * 2 * Math.PI / 13
        return (w.width / 2f + size * 0.385f * cos(a)).toFloat() to (w.height / 2f + size * 0.385f * sin(a)).toFloat()
    }

    private fun press(root: View, label: String) {
        val v = views(root).first { (it is TextView && it.text.toString() == label) || it.contentDescription?.toString() == label }
        v.performClick()
    }

    @Test
    fun holdKeepAndVolume() {
        val app = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val screen = app.window.decorView
        val wheel = app.wheel
        assertTrue("laid out", wheel.width > 0)
        shoot(screen, "pipe-1-start")

        // plays while the finger is down, stops when it lifts
        val (x0, y0) = center(wheel, 0)
        touch(wheel, MotionEvent.ACTION_DOWN, x0, y0)
        assertEquals(60, app.pipe.now)
        assertEquals(60, wheel.sounding)
        shoot(screen, "pipe-2-hold")
        // sliding to another key changes the note
        val (x9, y9) = center(wheel, 9)
        touch(wheel, MotionEvent.ACTION_MOVE, x9, y9)
        assertEquals(69, app.pipe.now)
        touch(wheel, MotionEvent.ACTION_UP, x9, y9)
        assertEquals(-1, app.pipe.now)
        assertEquals(-1, wheel.sounding)

        // keep sounding: a tap starts it, a second tap on the same key stops it, another key switches
        press(screen, "Keep sounding")
        touch(wheel, MotionEvent.ACTION_DOWN, x0, y0); touch(wheel, MotionEvent.ACTION_UP, x0, y0)
        assertEquals(60, app.pipe.now)
        touch(wheel, MotionEvent.ACTION_DOWN, x9, y9); touch(wheel, MotionEvent.ACTION_UP, x9, y9)
        assertEquals(69, app.pipe.now)
        shoot(screen, "pipe-3-keep")
        touch(wheel, MotionEvent.ACTION_DOWN, x9, y9); touch(wheel, MotionEvent.ACTION_UP, x9, y9)
        assertEquals(-1, app.pipe.now)

        // a touch in the middle, off every key, does nothing
        app.pipe.stop()
        touch(wheel, MotionEvent.ACTION_DOWN, wheel.width / 2f, wheel.height / 2f)
        touch(wheel, MotionEvent.ACTION_UP, wheel.width / 2f, wheel.height / 2f)
        assertEquals(-1, app.pipe.now)

        // the volume meter follows the phone's volume, and dragging it changes it
        val meter = views(screen).filterIsInstance<VolumeMeter>().single()
        val audio = app.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        assertTrue(abs(meter.fraction - (max / 2) / max.toFloat()) < 0.01f)
        touch(meter, MotionEvent.ACTION_DOWN, meter.width * 0.99f - 70 * app.resources.displayMetrics.density, 20f)
        assertEquals(max, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(1f, meter.fraction, 0.001f)
        shoot(screen, "pipe-4-loud")
    }

    @Test
    fun updateBannerOffersAndCloses() {
        val app = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val screen = app.window.decorView
        val banner = views(screen).filterIsInstance<com.flyboybyte.shared.UpdateBanner>().single()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, banner.visibility)
        Updater.offerForTest(Updater.Update("9.9.9", "• Faster start\n• New look", "https://github.com/x/y/a.apk", 31000, null))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, banner.visibility)
        val texts = views(banner).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.any { it.startsWith("Version 9.9.9 is available") })
        assertTrue(texts.contains("Update"))
        shoot(screen, "pipe-5-update")
        press(banner, "Not now")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, banner.visibility)
        Updater.offerForTest(null)
    }

    @Test
    fun toneIsInTune() {
        for (midi in listOf(60, 69, 72, 77)) {
            val loop = Tone.loop(Tone.RATE, midi)
            // rising zero crossings of a whole-cycle loop are its cycle count
            var crossings = 0
            for (i in 1 until loop.size) if (loop[i - 1] < 0 && loop[i] >= 0) crossings++
            val hz = crossings * Tone.RATE.toDouble() / loop.size
            // the reed's strong harmonics add crossings, so only test the fundamental by correlation
            var best = 0.0
            var bestHz = 0.0
            val want = Tone.hz(midi.toDouble())
            for (c in -30..30) {
                val f = want * Math.pow(2.0, c / 1200.0)
                var re = 0.0; var im = 0.0
                for (i in loop.indices) { val p = 2 * Math.PI * f * i / Tone.RATE; re += loop[i] * cos(p); im += loop[i] * sin(p) }
                val m = re * re + im * im
                if (m > best) { best = m; bestHz = f }
            }
            assertTrue("$midi: found $bestHz wanted $want (loop gave $hz)", abs(1200 * Math.log(bestHz / want) / Math.log(2.0)) < 3)
        }
        // tuning moves every note
        assertEquals(Tone.hz(69.0, 442.0), 442.0, 1e-9)
        assertEquals("A", Tone.name(69))
        assertEquals("E♭", Tone.name(63))
    }
}
