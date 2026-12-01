package com.flyboybyte.voicestudio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import kotlin.math.sin

/**
 * Opens the real activity on the build machine and presses through its screens, on the oldest and a
 * current Android. Sound hardware is not exercised: that needs a phone.
 * Set SCREENSHOT_DIR to also save pictures.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-night-xhdpi")
class ScreensTest {
    private fun MainActivity.settle(until: () -> Boolean = { true }) {
        val end = System.currentTimeMillis() + 15000
        do {
            work.submit {}.get()
            disk.submit {}.get()
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(20)
        } while (System.currentTimeMillis() < end)
        throw AssertionError("timed out")
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun press(root: View, label: String) {
        val view = views(root).firstOrNull { (it is TextView && it.text.toString() == label) || it.contentDescription?.toString() == label }
        assertNotNull("no control called $label", view)
        var target: View = view!!
        while (!target.hasOnClickListeners()) target = target.parent as View
        target.performClick()
    }

    private fun shoot(view: View, name: String) {
        val folder = System.getenv("SCREENSHOT_DIR") ?: return
        if (view.width == 0 || view.height == 0) return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun walkThrough(tag: String) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = controller.get()
        app.settle { app.s.song.id.isNotEmpty() }
        val screen = app.window.decorView
        shoot(screen, "$tag-1-empty")

        // four sung parts, each a different note with a little vibrato
        val notes = listOf(220.0, 330.0, 277.18, 165.0)
        for ((i, hz) in notes.withIndex()) {
            val take = ShortArray(RATE * (4 - i % 2)) { n ->
                val t = n.toDouble() / RATE
                val fade = minOf(1.0, (t % 1.3) * 9, (1.3 - t % 1.3) * 9)
                Dsp.toShortSample((0.4 * fade * sin(2 * Math.PI * hz * t + 1.5 * sin(2 * Math.PI * 5 * t))).toFloat())
            }
            var saved = false
            app.setTake(i, take, 0) { saved = true }
            app.settle { saved }
        }
        app.settle { app.s.takes.all { app.s.pitches[it!!]?.isNotEmpty() == true } }
        app.s.playhead = 0.6
        app.refresh()
        app.renderTransport()
        shadowOf(Looper.getMainLooper()).idle()
        shoot(screen, "$tag-2-four")
        press(screen, "Notes")
        shadowOf(Looper.getMainLooper()).idle()
        shoot(screen, "$tag-3-notes")
        press(screen, "Waves")

        fun sheet(open: String, name: String, then: (View) -> Unit = {}) {
            press(screen, open)
            app.settle { ShadowDialog.getLatestDialog()?.isShowing == true }
            val dialog = ShadowDialog.getLatestDialog()
            val root = dialog.window!!.decorView
            then(root)
            shadowOf(Looper.getMainLooper()).idle()
            shoot(root, "$tag-$name")
            dialog.dismiss()
        }
        sheet("Pitch " + Dsp.pitchClass(app.s.song.keyNote.toDouble()), "pitch") { press(it, "F to F") }
        sheet("Export", "export")
        sheet("Sound setup", "sound") { press(it, "Back to automatic") }
        sheet("Reverb 15%", "reverb")
        sheet("Speed 100%", "speed") { press(it, "70%") }
        sheet("Loop", "loop") { press(it, "Start here (0:00.6)") }
        sheet("Lyrics", "lyrics")
        sheet(app.s.song.bpm.toString() + " bpm · count-in", "tempo")
        sheet("Settings for Tenor", "voice") { press(it, "+10") }
        assertEquals(10, app.s.song.tracks[1].nudgeMs)
        sheet("Menu", "menu") { press(it, "How it works") }
        sheet(app.s.song.name, "songs")

        press(screen, "Mute Lead")
        assertTrue(app.s.song.tracks[0].muted)
        press(screen, "+  Add a voice")
        assertEquals(5, app.s.takes.size)

        val first = app.s.song.id
        press(screen, "New song")
        app.settle { app.s.song.id != first }
        assertTrue(app.s.takes.all { it == null })

        // leaving and coming back keeps the work
        controller.pause().stop()
        controller.destroy()
        val again = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        again.settle { again.s.song.id.isNotEmpty() }
        val saved = again.store.load(first)!!
        assertEquals(5, saved.tracks.size)
        assertNotNull(again.store.readTake(first, saved.tracks[0].file!!, RATE))
    }

    @Test @Config(sdk = [26])
    fun oldestSupportedAndroid() = walkThrough("api26")

    @Test @Config(sdk = [35])
    fun currentAndroid() = walkThrough("api35")
}
