package com.iptvapp.support

import android.app.Activity
import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** The picture of the screen on real views: private parts covered, nothing when it's locked or stale. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w640dp-h360dp-mdpi")
class SupportPictureAndroidTest {

    private lateinit var activity: Activity
    private lateinit var field: EditText
    private lateinit var address: TextView
    private lateinit var account: TextView
    private lateinit var playback: Button
    private lateinit var video: android.view.TextureView

    private fun screen() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        activity = controller.get()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        fun text(t: String) = TextView(activity).apply {
            text = t; textSize = 20f; setTextColor(Color.BLACK); setBackgroundColor(Color.WHITE); root.addView(this, LinearLayout.LayoutParams(-1, 60))
        }
        playback = Button(activity).apply { text = "Playback"; setBackgroundColor(Color.WHITE); setTextColor(Color.BLACK); root.addView(this, LinearLayout.LayoutParams(-1, 60)) }
        address = text("Server http://tv.example.com:8080")
        account = text("Account: joe")
        field = EditText(activity).apply { hint = "Search"; setText("my search"); setBackgroundColor(Color.WHITE); root.addView(this, LinearLayout.LayoutParams(-1, 60)) }
        video = android.view.TextureView(activity).also { root.addView(it, LinearLayout.LayoutParams(-1, 60)) }
        activity.setContentView(root)
        controller.visible().windowFocusChanged(true)
        FamilySupport.useFrontForTest(activity)
        SupportRemoteAndroid.privateWords = listOf("joe")
    }

    @After
    fun tearDown() {
        FamilySupport.useFrontForTest(null)
        SupportRemoteAndroid.privateWords = null
    }

    /** The middle of [v] on the picture, as a colour. */
    private fun colourAt(jpeg: ByteArray, v: View): Int {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val root = activity.window.decorView
        val r = Rect()
        v.getGlobalVisibleRect(r)
        val x = r.centerX() * bmp.width / root.width
        val y = r.centerY() * bmp.height / root.height
        return bmp.getPixel(x, y)
    }

    private fun isCover(c: Int) = abs(Color.red(c) - 0x2A) < 20 && abs(Color.green(c) - 0x2F) < 20 && abs(Color.blue(c) - 0x36) < 20

    @Test
    fun textBoxesAndPrivateTextAreCovered() {
        screen()
        val sc = SupportRemoteAndroid.screen()
        assertNull(sc.lock)
        assertTrue(sc.items.all { it.box != null })
        val jpeg = runBlocking { SupportRemoteAndroid.picture(sc) }
        assertNotNull(jpeg)
        assertTrue("text box", isCover(colourAt(jpeg!!, field)))
        assertTrue("server address", isCover(colourAt(jpeg, address)))
        assertTrue("login", isCover(colourAt(jpeg, account)))
        assertTrue("video", isCover(colourAt(jpeg, video)))
        assertTrue("an ordinary button shows", !isCover(colourAt(jpeg, playback)))
    }

    @Test
    fun noPictureOfAStaleOrLockedScreen() {
        screen()
        val old = SupportRemoteAndroid.screen()
        playback.text = "Playback settings"
        SupportRemoteAndroid.screen()
        assertNull(runBlocking { SupportRemoteAndroid.picture(old) })
        // Until the words to hide are loaded, nothing is shared.
        SupportRemoteAndroid.privateWords = null
        val locked = SupportRemoteAndroid.screen()
        assertNotNull(locked.lock)
        assertNull(runBlocking { SupportRemoteAndroid.picture(locked) })
    }
}
