package com.iptvapp.ui.cinematic

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.KeyEvent
import com.iptvapp.testing.ScreenRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pictures of the Cinematic screens into app/build/cine-shots (run with CINE_SHOTS=1). The artwork is drawn here, not anyone's. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class CineScreenshots {

    @get:Rule val screens = ScreenRule()
    private val out = File(System.getProperty("user.dir"), "build/cine-shots").apply { mkdirs() }

    private fun art(name: String, w: Int = 400, h: Int = 600): String {
        val hue = (name.hashCode() and 0x7FFFFFFF) % 360f
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun hsv(h2: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf((h2 + 360) % 360, s, v))
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), hsv(hue, 0.55f, 0.35f), hsv(hue + 50, 0.6f, 0.75f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.72f, h * 0.38f, h * 0.35f, Color.argb(230, 255, 232, 190), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        for (layer in 0..2) {
            p.color = hsv(hue + 20, 0.5f, 0.30f - layer * 0.09f)
            val path = Path().apply {
                moveTo(0f, h.toFloat())
                val base = h * (0.62f + layer * 0.12f)
                for (i in 0..12) lineTo(w * i / 12f, base + kotlin.math.sin(i * 1.3 + layer * 2 + hue) .toFloat() * h * 0.05f)
                lineTo(w.toFloat(), h.toFloat()); close()
            }
            c.drawPath(path, p)
        }
        val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return "data:image/png;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun shoot(s: CineStage, name: String) {
        s.settle(25)
        val root = s.activity.window.decorView
        println("$name: on ${s.focusedWords}, touch mode ${root.isInTouchMode}, state ${s.focused?.drawableState?.toList()}")
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun home() {
        assumeTrue(System.getenv("CINE_SHOTS") == "1")
        val s = CineStage(screens) { art(CineHomeModel.titleOf(it), 1280, 720) }
        s.show(CineSamples.home { art(it) })
        shoot(s, "home-1-resume")
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        shoot(s, "home-2-favorites")
        repeat(2) { s.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        shoot(s, "home-3-rows")
        val none = CineStage(screens)
        none.show(emptyList())
        shoot(none, "home-4-nothing-yet")
    }
}
