package com.iptvapp.screensaver

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.KeyEvent
import com.iptvapp.ui.screensaver.ScreensaverActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Renders every mode at TV size into app/build/screensaver-shots (run with -PscreensaverShots).
 * The artwork is generated stand-in art, not anyone's real posters.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ScreensaverScreenshots {

    private val out = File(System.getProperty("user.dir"), "build/screensaver-shots").apply { mkdirs() }

    private fun art(name: String, hueA: Int, hueB: Int, w: Int = 1280, h: Int = 720): String {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), hueA, hueB, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.7f, h * 0.35f, h * 0.6f, Color.argb(170, 255, 214, 150), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.7f, h * 0.35f, h * 0.6f, p)
        p.shader = null; p.color = Color.argb(200, 8, 10, 14)
        val path = android.graphics.Path().apply {
            moveTo(0f, h * 0.78f); lineTo(w * 0.2f, h * 0.62f); lineTo(w * 0.38f, h * 0.74f); lineTo(w * 0.6f, h * 0.55f)
            lineTo(w * 0.8f, h * 0.7f); lineTo(w.toFloat(), h * 0.6f); lineTo(w.toFloat(), h.toFloat()); lineTo(0f, h.toFloat()); close()
        }
        c.drawPath(path, p)
        val f = File(out, "art-$name.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f.toURI().toString()
    }

    @Test
    fun everyMode() {
        assumeTrue(System.getProperty("screensaverShots") == "1" || System.getenv("SCREENSAVER_SHOTS") == "1")
        val a1 = art("a", Color.parseColor("#1B2B4A"), Color.parseColor("#7A3B2E"))
        val a2 = art("b", Color.parseColor("#0E3B2E"), Color.parseColor("#3C2A5E"))
        val a3 = art("c", Color.parseColor("#3A1E12"), Color.parseColor("#12324A"))
        val base = ScreensaverSamples.snapshot()
        val snap = base.copy(features = base.features.mapIndexed { i, f -> f.copy(art = listOf(a1, a2, a3)[i % 3]) },
            resume = base.resume.mapIndexed { i, r -> r.copy(art = listOf(a2, a3)[i % 2]) })
        val c = Robolectric.buildActivity(ScreensaverActivity::class.java).setup().visible()
        val a = c.get()
        for (m in ScreensaverMode.entries) {
            a.showForTest(snap, ScreensaverSamples.settings.copy(photoSource = PhotoSource.SCENIC), m)
            settle()
            shoot(a, m.id)
        }
        a.showForTest(snap, ScreensaverSamples.settings, ScreensaverMode.CINEMATIC)
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        settle()
        shoot(a, "cinematic-interactive")
    }

    private fun settle() {
        repeat(30) { ShadowLooper.idleMainLooper(); Thread.sleep(100) }
    }

    private fun shoot(a: ScreensaverActivity, name: String) {
        val root = a.window.decorView
        val bmp = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(out, "screensaver-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
