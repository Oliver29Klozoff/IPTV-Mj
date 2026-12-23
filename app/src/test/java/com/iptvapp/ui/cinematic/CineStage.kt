package com.iptvapp.ui.cinematic

import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import com.iptvapp.R
import com.iptvapp.data.home.CardDensity
import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.theme.AppBaseTheme
import com.iptvapp.databinding.ViewCineHomeBinding
import com.iptvapp.testing.ScreenRule
import com.iptvapp.util.RackAccent
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper

/** Cinematic's Home on a bare screen, with a host that only notes what was asked of it. */
class CineStage(screens: ScreenRule, private val backdropFor: (HomeCard) -> String? = { null }) {
    val asked = ArrayList<String>()
    val home: CineHome
    val bar: CineBar
    val root: android.view.ViewGroup
    init {
        // A remote, not a finger: the views here only take the focus that way.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    val activity: AppCompatActivity = screens.track(Robolectric.buildActivity(Host::class.java)).setup().visible().get()

    class Host : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(R.style.Theme_IptvApp)
            super.onCreate(savedInstanceState)
        }
    }

    init {
        val b = ViewCineHomeBinding.inflate(activity.layoutInflater)
        val barViews = com.iptvapp.databinding.ViewCineBarBinding.inflate(activity.layoutInflater)
        root = android.widget.FrameLayout(activity).apply { addView(b.root); addView(barViews.root) }
        activity.setContentView(root)
        bar = CineBar(barViews, { asked += "nav $it" }, { items -> asked += "more ${items.joinToString(",") { it.id }}" })
        bar.visible = true
        home = CineHome(b, bar, object : CineRows.Host {
            override fun resume(card: HomeCard) { asked += "resume ${CineHomeModel.titleOf(card)}" }
            override fun open(card: HomeCard) { asked += "open ${CineHomeModel.titleOf(card)}" }
            override fun cardMenu(row: HomeRow, card: HomeCard) { asked += "menu ${CineHomeModel.titleOf(card)}" }
            override fun guide() { asked += "guide" }
            override fun customize() { asked += "customize" }
            override fun backdrop(card: HomeCard, ready: (String) -> Unit) { asked += "backdrop"; backdropFor(card)?.let(ready) }
        })
        val style = CineStyle(activity, AppBaseTheme.GRAPHITE, RackAccent.Accent(0xFF7CF0C6.toInt(), null))
        bar.style(style)
        home.style(style, CardDensity.STANDARD)
        bar.places(com.iptvapp.data.home.TvSidebar.Entry.entries.map { it.id }, listOf(CineHomeModel.NavItem("settings", "Settings")))
        bar.clock("8:42 PM")
    }

    fun show(rows: List<HomeRow>) {
        home.show()
        home.submit(rows)
        settle()
    }

    fun settle(times: Int = 6) = repeat(times) { ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20) }

    /** As TvHomeActivity passes a key on. Returns what CineHome said. */
    fun press(code: Int): Boolean? {
        var answer: Boolean? = null
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val e = KeyEvent(action, code)
            val r = home.key(e)
            if (action == KeyEvent.ACTION_DOWN) answer = r
            if (r == false && !activity.window.superDispatchKeyEvent(e) && action == KeyEvent.ACTION_DOWN) moveFocus(code)
        }
        settle(3)
        return answer
    }

    /** What the window does with an arrow no view took. */
    private fun moveFocus(code: Int) {
        val direction = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> android.view.View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.View.FOCUS_RIGHT
            else -> return
        }
        focused?.focusSearch(direction)?.requestFocus(direction)
    }

    val focused get() = root.findFocus()
    /** The focused thing, in the words on it (or its description). */
    val focusedWords get() = focused?.let { (it.contentDescription ?: (it as? android.widget.TextView)?.text)?.toString() }
}
