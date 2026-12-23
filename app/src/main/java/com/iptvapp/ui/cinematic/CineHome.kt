package com.iptvapp.ui.cinematic

import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.iptvapp.R
import com.iptvapp.data.home.CardDensity
import com.iptvapp.data.home.HomeRow
import com.iptvapp.databinding.ViewCineHomeBinding
import com.iptvapp.ui.search.SearchHitUi

/**
 * The Cinematic Home on a TV, under the bar (CineBar): one still picture with what to carry on with,
 * favorite channels under it, then the rows. It only draws and moves the focus; what is in it comes
 * from SmartHome (CineHomeModel), and opening anything goes through [host]. Nothing here plays.
 */
class CineHome(val b: ViewCineHomeBinding, private val bar: CineBar, private val host: CineRows.Host) {

    private var style: CineStyle? = null
    private var backdropOf: String? = null
    private val rows = CineRows(b.root.context, host, ownPicture = false) { b.root.width }
    private val list get() = b.cineRows
    private val ctx get() = b.root.context
    val showing get() = b.root.visibility == View.VISIBLE

    init {
        // CineStyle paints this from the theme; the engine would repaint its greys as Classic's.
        b.root.setTag(R.id.theme_engine_skip, true)
        list.layoutManager = object : LinearLayoutManager(ctx) {
            // The rows around the screen are ready, so Up and Down can focus them straight away.
            override fun calculateExtraLayoutSpace(state: RecyclerView.State, extra: IntArray) {
                extra[0] = list.height
                extra[1] = list.height
            }
        }
        list.itemAnimator = null
        list.adapter = rows
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = followScroll()
        })
        // Card sizes come from the screen's width.
        b.root.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) v.post { rows.redraw() } }
    }

    fun style(s: CineStyle, density: CardDensity) {
        style = s
        val bg = s.theme.backgroundColor
        b.root.setBackgroundColor(bg)
        fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
        b.cineScrimSide.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(fade(250), fade(225), fade(120), fade(25), fade(60)))
        b.cineScrimBottom.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(fade(170), fade(30), fade(0), fade(130), bg))
        rows.style(s, density)
    }

    // ── What it shows ────────────────────────────────────────────────────────

    // Where the remote was when a section opened over Home, for Back.
    private var left: View? = null
    // Opened before there was anything to show: Resume takes the remote once it is there.
    private var startWhenFilled = false

    fun show() {
        b.root.visibility = View.VISIBLE
        followScroll()
        val back = left
        left = null
        b.root.post {
            if (!showing) return@post
            // Android gives the remote to the first thing it finds: ask for ours whatever has it.
            if (back != null && back.isAttachedToWindow && back.isShown && back.requestFocus()) return@post
            startWhenFilled = rows.itemCount == 0
            focusStart()
        }
    }

    fun hide() {
        left = b.root.findFocus()
        b.root.visibility = View.GONE
    }

    fun submit(all: List<HomeRow>) {
        val had = b.root.hasFocus()
        val was = focusedCard()
        val home = CineHomeModel.build(all)
        // Watched from a row, it is what Resume offers now: the remote goes up with it.
        val moved = was != null && was == home.hero.card?.let(CineHomeModel::keyOf) && home.hero.kind == CineHomeModel.HeroKind.RESUME
        rows.submit(home) {
            // The focused card can be gone (finished, removed): never leave the remote on nothing.
            list.post {
                if (!showing) return@post
                if (startWhenFilled || moved || (had && !b.root.hasFocus())) { startWhenFilled = false; focusStart() }
            }
        }
        drawBackdrop(home.hero)
    }

    private fun drawBackdrop(hero: CineHomeModel.Hero) {
        val image = b.cineBackdrop
        val card = hero.card?.takeIf { hero.kind == CineHomeModel.HeroKind.RESUME }
        val key = card?.let { CineHomeModel.titleOf(it) } ?: "\u0000${hero.title}"
        if (key == backdropOf) return
        backdropOf = key
        image.background = style?.tint(hero.title.ifBlank { "MKTV" })
        if (card == null) { Glide.with(image).clear(image); return }
        // The poster stands in at once (it is cached), then the wide picture when there is one.
        load(image, SearchHitUi.imageOf(card.hit))
        host.backdrop(card) { url -> if (backdropOf == key) load(image, url) }
    }

    /** At most half a screen's pixels each way, in the smaller format: a TV box has little memory for pictures. */
    private fun load(image: ImageView, url: String?) {
        if (url.isNullOrBlank()) { Glide.with(image).clear(image); return }
        Glide.with(image).load(url).format(DecodeFormat.PREFER_RGB_565).override(960, 540).centerCrop()
            .placeholder(image.drawable).dontAnimate().into(image)
    }

    private fun followScroll() {
        val top = list.findViewHolderForAdapterPosition(0)?.itemView
        val gone = if (top == null) list.height else (list.paddingTop - top.top).coerceAtLeast(0)
        b.cineBackdropBox.translationY = -gone.toFloat()
        // Rows pass under a solid bar; over the picture it is see-through.
        if (showing) bar.solid((gone / (list.paddingTop * 0.6f).coerceAtLeast(1f)).coerceIn(0f, 1f))
        b.cineBackdropBox.alpha = (1f - gone / (b.cineBackdropBox.height * 0.8f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    // ── Focus ────────────────────────────────────────────────────────────────

    /** Resume (or what is there instead), with the top of Home showing; the bar until there is one. */
    fun focusStart() {
        if (rows.itemCount == 0) { bar.focus(); return }
        if (mainButton()?.requestFocus() == true) { scrollTo(0); return }
        list.scrollToPosition(0)
        list.post { if (showing && mainButton()?.requestFocus() != true) bar.focus() }
    }

    /** The card with the remote on it, by [CineHomeModel.keyOf]. */
    private fun focusedCard(): String? = b.root.findFocus()?.takeIf { cardsOf(it) != null }?.let(rows::keyOf)

    /** Back here, or the title didn't open: Resume says what it does again. */
    fun resumeReady() = rows.resumeReady()

    private fun mainButton(): View? = list.findViewHolderForAdapterPosition(0)?.itemView?.findViewById(R.id.btnCineMain)

    /**
     * The remote on this screen. True: handled. False: let the views move the focus themselves
     * (sideways, OK). Null: not ours (numbers, Menu, Back out of MKTV).
     */
    fun key(event: KeyEvent): Boolean? {
        if (!showing) return null
        startWhenFilled = false
        val focused = b.root.findFocus()
        val down = event.action == KeyEvent.ACTION_DOWN
        val inBar = bar.hasFocus
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                // Rows → top → Home in the bar → out of MKTV, as Back works in Classic.
                if (bar.onHome) return null
                if (down) { if (!inBar && rowOf(focused) > 0) focusStart() else bar.focus() }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> {
                if (!down) return true
                val goingDown = event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                if (inBar) {
                    if (goingDown && rows.itemCount > 0) focusStart()
                    return true
                }
                if (focused == null) { focusStart(); return true }
                val from = rowOf(focused)
                val to = from + if (goingDown) 1 else -1
                when {
                    from < 0 -> focusStart()
                    to < 0 -> bar.focus()
                    to < rows.itemCount -> focusRow(to, centerX(focused))
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (inBar) return bar.atEnd(right = event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                if (focused == null) { if (down) focusStart(); return true }
                // The ends of a row stop there instead of jumping to another one.
                val cards = cardsOf(focused) ?: return false
                val at = cards.getChildAdapterPosition(cards.findContainingItemView(focused) ?: return false)
                val last = (cards.adapter?.itemCount ?: 0) - 1
                val end = if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) at == 0 else at == last
                return if (end) true else false
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return false
        }
        return null
    }

    private fun rowOf(v: View?): Int = v?.let { list.findContainingItemView(it) }?.let { list.getChildAdapterPosition(it) } ?: -1

    private fun cardsOf(v: View): RecyclerView? =
        generateSequence(v.parent) { it.parent }.filterIsInstance<RecyclerView>().firstOrNull()?.takeIf { it !== list }

    private fun centerX(v: View): Int {
        val at = IntArray(2)
        v.getLocationOnScreen(at)
        return at[0] + v.width / 2
    }

    /** Focuses row [position], on the card nearest [nearX] so Up and Down keep their column. */
    private fun focusRow(position: Int, nearX: Int) {
        fun now(): Boolean {
            val view = list.findViewHolderForAdapterPosition(position)?.itemView ?: return false
            if (position == 0) return view.findViewById<View>(R.id.btnCineMain).requestFocus()
            val cards = view.findViewById<RecyclerView>(R.id.cineRowCards)
            val pick: View? = if (cards.visibility != View.VISIBLE) view.findViewById(R.id.cineRowHint)
            else (0 until cards.childCount).map { cards.getChildAt(it).findViewById<View>(R.id.cineCardFrame) }
                .minByOrNull { kotlin.math.abs(centerX(it) - nearX) }
            return pick?.requestFocus() == true
        }
        if (now()) {
            scrollTo(position)
        } else {
            list.scrollToPosition(position)
            list.post { if (showing) { now(); scrollTo(position) } }
        }
    }

    /** Brings the whole of row [position], its name included, between the bar and the bottom. */
    private fun scrollTo(position: Int) {
        val view = list.findViewHolderForAdapterPosition(position)?.itemView ?: run { list.scrollToPosition(position); return }
        val top = list.paddingTop
        val bottom = list.height - list.paddingBottom
        val dy = when {
            position == 0 -> view.top - top
            // Already whole on screen: nothing moves (the favorites under Resume).
            view.top >= top && view.bottom <= bottom -> 0
            view.bottom - view.top > bottom - top || view.top < top -> view.top - top
            else -> view.bottom - bottom
        }
        if (dy != 0) list.smoothScrollBy(0, dy)
    }
}
