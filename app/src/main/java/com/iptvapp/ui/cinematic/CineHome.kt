package com.iptvapp.ui.cinematic

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.iptvapp.R
import com.iptvapp.data.home.CardDensity
import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.search.SearchHit
import com.iptvapp.databinding.ItemCineCardBinding
import com.iptvapp.databinding.ItemCineHeroBinding
import com.iptvapp.databinding.ItemCineRowBinding
import com.iptvapp.databinding.ViewCineHomeBinding
import com.iptvapp.ui.search.SearchHitUi

/**
 * The Cinematic Home on a TV: a bar along the top, one still picture with what to carry on with,
 * favorite channels under it, then the rows. It only draws and moves the focus; what is in it comes
 * from SmartHome (CineHomeModel), and opening anything goes through [host]. Nothing here plays.
 */
class CineHome(val b: ViewCineHomeBinding, private val host: Host) {

    interface Host {
        fun resume(card: HomeCard)
        fun open(card: HomeCard)
        fun cardMenu(row: HomeRow, card: HomeCard)
        fun guide()
        fun customize()
        fun nav(id: String)
        fun more(items: List<CineHomeModel.NavItem>)
        /** A wide picture for [card] when the provider has one. Asked once per title shown. */
        fun backdrop(card: HomeCard, ready: (String) -> Unit)
    }

    private var style: CineStyle? = null
    private var density = CardDensity.STANDARD
    private var backdropOf: String? = null
    private val pool = RecyclerView.RecycledViewPool()
    private val rows = Rows()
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
        this.density = density
        style = s
        val bg = s.theme.backgroundColor
        b.root.setBackgroundColor(bg)
        fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
        b.cineScrimSide.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(fade(250), fade(225), fade(120), fade(25), fade(60)))
        b.cineScrimBottom.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(fade(170), fade(30), fade(0), fade(130), bg))
        b.cineTopBar.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fade(235), fade(180), fade(0)))
        b.cineBarSolid.setBackgroundColor(bg)
        b.cineWordmark.setTextColor(s.accent.start)
        b.cineClock.setTextColor(s.text)
        rows.redraw()
        drawNav()
    }

    // ── The bar ──────────────────────────────────────────────────────────────

    private var navItems: List<CineHomeModel.NavItem> = emptyList()
    private var moreItems: List<CineHomeModel.NavItem> = emptyList()

    /** [shown]: sidebar entries showing now (Customize Sidebar); [extra] always go under More. */
    fun nav(shown: List<String>, extra: List<CineHomeModel.NavItem>) {
        val (bar, more) = CineHomeModel.bar(shown)
        if (bar == navItems && more + extra == moreItems) return
        navItems = bar
        moreItems = more + extra
        drawNav()
    }

    private fun drawNav() {
        val s = style ?: return
        val focused = (0 until b.cineNav.childCount).firstOrNull { b.cineNav.getChildAt(it).isFocused }
        b.cineNav.removeAllViews()
        fun add(label: String, current: Boolean, click: () -> Unit) = b.cineNav.addView(TextView(ctx).apply {
            text = label
            textSize = 17f
            typeface = ResourcesCompat.getFont(ctx, R.font.barlow_semibold)
            gravity = android.view.Gravity.CENTER
            minHeight = s.dp(38)
            setPadding(s.dp(14), 0, s.dp(14), 0)
            isFocusable = true
            isClickable = true
            if (current) contentDescription = "$label, open"
            s.nav(this, current)
            setOnClickListener { click() }
        })
        navItems.forEach { item -> add(item.label, item.id == HOME) { if (item.id == HOME) focusStart() else host.nav(item.id) } }
        if (moreItems.isNotEmpty()) add(ctx.getString(R.string.cine_more), false) { host.more(moreItems) }
        focused?.let { b.cineNav.getChildAt(it.coerceAtMost(b.cineNav.childCount - 1))?.requestFocus() }
    }

    fun clock(text: CharSequence) { b.cineClock.text = text }

    // ── What it shows ────────────────────────────────────────────────────────

    // Where the remote was when a section opened over Home, for Back.
    private var left: View? = null
    // Opened before there was anything to show: Resume takes the remote once it is there.
    private var startWhenFilled = false

    fun show() {
        b.root.visibility = View.VISIBLE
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
        rows.submitList(listOf<Item>(Item.Top(home.hero)) + home.rows.map { Item.Line(it) }) {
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
        b.cineBarSolid.alpha = (gone / (b.cineTopBar.height * 0.6f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        b.cineBackdropBox.alpha = (1f - gone / (b.cineBackdropBox.height * 0.8f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    // ── Focus ────────────────────────────────────────────────────────────────

    /** Resume (or what is there instead), with the top of Home showing; the bar until there is one. */
    fun focusStart() {
        if (rows.itemCount == 0) { b.cineNav.getChildAt(0)?.requestFocus(); return }
        if (mainButton()?.requestFocus() == true) { scrollTo(0); return }
        list.scrollToPosition(0)
        list.post { if (showing && mainButton()?.requestFocus() != true) b.cineNav.getChildAt(0)?.requestFocus() }
    }

    /** The card with the remote on it, by [CineHomeModel.keyOf]. */
    private fun focusedCard(): String? {
        val focused = b.root.findFocus() ?: return null
        val cards = cardsOf(focused) ?: return null
        val holder = cards.findContainingViewHolder(focused) ?: return null
        return (cards.adapter as? Cards)?.keyAt(holder.bindingAdapterPosition)
    }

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
        val inBar = focused != null && focused.parent === b.cineNav
        val home = b.cineNav.getChildAt(0)
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                // Rows → top → Home in the bar → out of MKTV, as Back works in Classic.
                if (inBar && focused === home) return null
                if (down) { if (!inBar && rowOf(focused) > 0) focusStart() else home?.requestFocus() }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> {
                if (!down) return true
                if (focused == null) { focusStart(); return true }
                val goingDown = event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                if (inBar) {
                    if (goingDown && rows.itemCount > 0) focusStart()
                    return true
                }
                val from = rowOf(focused)
                val to = from + if (goingDown) 1 else -1
                when {
                    from < 0 -> focusStart()
                    to < 0 -> home?.requestFocus()
                    to < rows.itemCount -> focusRow(to, centerX(focused))
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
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

    // ── Rows ─────────────────────────────────────────────────────────────────

    private sealed class Item {
        data class Top(val hero: CineHomeModel.Hero) : Item()
        data class Line(val row: CineHomeModel.Row) : Item()
    }

    private object ItemDiff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(a: Item, b: Item) =
            if (a is Item.Line && b is Item.Line) a.row.row.id == b.row.row.id else a is Item.Top && b is Item.Top
        override fun areContentsTheSame(a: Item, b: Item) = a == b
    }

    private object CardDiff : DiffUtil.ItemCallback<HomeCard>() {
        override fun areItemsTheSame(a: HomeCard, b: HomeCard) = CineHomeModel.keyOf(a) == CineHomeModel.keyOf(b)
        override fun areContentsTheSame(a: HomeCard, b: HomeCard) = a == b
    }

    private class HeroHolder(val h: ItemCineHeroBinding) : RecyclerView.ViewHolder(h.root)

    private inner class RowHolder(val r: ItemCineRowBinding) : RecyclerView.ViewHolder(r.root) {
        val cards = Cards()

        init {
            r.cineRowCards.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            r.cineRowCards.itemAnimator = null
            r.cineRowCards.adapter = cards
            r.cineRowCards.setRecycledViewPool(pool)
        }
    }

    private inner class Rows : ListAdapter<Item, RecyclerView.ViewHolder>(ItemDiff) {
        /** New colours or sizes: every card is made again. */
        @Suppress("NotifyDataSetChanged")
        fun redraw() {
            if (style == null) return
            pool.clear()
            // New holders too, so no row keeps cards of the old size.
            val now = list.adapter
            list.adapter = null
            list.recycledViewPool.clear()
            list.adapter = now
        }

        override fun getItemViewType(position: Int) = if (getItem(position) is Item.Top) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) HeroHolder(ItemCineHeroBinding.inflate(inflater, parent, false))
            else RowHolder(ItemCineRowBinding.inflate(inflater, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val s = style ?: return
            when (val item = getItem(position)) {
                is Item.Top -> bindHero(s, (holder as HeroHolder).h, item.hero)
                is Item.Line -> bindRow(s, holder as RowHolder, item.row)
            }
        }
    }

    private fun bindHero(s: CineStyle, h: ItemCineHeroBinding, hero: CineHomeModel.Hero) {
        h.cineHeroKicker.setTextColor(s.accent.start)
        h.cineHeroTitle.setTextColor(s.text)
        h.cineHeroDetail.setTextColor(s.textSoft)
        s.fill(h.btnCineMain)
        s.outline(h.btnCineGuide)
        s.progress(h.cineHeroProgress)
        val left = hero.remainingMs?.let { CineHomeModel.remaining(it) }
        val kicker: String
        val title: String
        val detail: String
        val button: Int
        when (hero.kind) {
            CineHomeModel.HeroKind.RESUME -> {
                kicker = ctx.getString(R.string.cine_continue)
                title = hero.title
                detail = listOfNotNull(hero.detail.ifBlank { null }, left).joinToString("  ·  ")
                button = R.string.cine_resume
            }
            CineHomeModel.HeroKind.LIVE -> {
                kicker = ctx.getString(R.string.cine_on_now)
                title = hero.detail.ifBlank { hero.title }
                detail = if (hero.detail.isBlank()) "" else hero.title
                button = R.string.cine_watch
            }
            CineHomeModel.HeroKind.GUIDE -> {
                kicker = ""
                title = ctx.getString(R.string.cine_welcome)
                detail = ctx.getString(R.string.cine_welcome_detail)
                button = R.string.cine_guide
            }
        }
        h.cineHeroKicker.text = kicker
        h.cineHeroTitle.text = title
        h.cineHeroDetail.text = detail
        h.cineHeroDetail.maxLines = if (hero.kind == CineHomeModel.HeroKind.GUIDE) 2 else 1
        h.cineHeroDetail.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
        h.cineHeroProgress.visibility = if (hero.progress == null) View.GONE else View.VISIBLE
        h.cineHeroProgress.progress = hero.progress ?: 0
        h.btnCineMain.setText(button)
        // What OK does, in full, for a screen reader.
        h.btnCineMain.contentDescription = listOf(ctx.getString(button), title, detail).filter { it.isNotBlank() }.joinToString(", ")
        h.btnCineMain.setOnClickListener {
            val card = hero.card
            when {
                card == null -> host.guide()
                hero.kind == CineHomeModel.HeroKind.RESUME -> { h.btnCineMain.setText(R.string.cine_opening); host.resume(card) }
                else -> host.open(card)
            }
        }
        h.btnCineGuide.visibility = if (hero.kind == CineHomeModel.HeroKind.GUIDE) View.GONE else View.VISIBLE
        h.btnCineGuide.setOnClickListener { host.guide() }
    }

    /** Back here, or the title didn't open: the button says what it does again. */
    fun resumeReady() {
        ((list.findViewHolderForAdapterPosition(0) as? HeroHolder)?.h?.btnCineMain)?.let {
            if (it.text == ctx.getString(R.string.cine_opening)) it.setText(R.string.cine_resume)
        }
    }

    private fun bindRow(s: CineStyle, holder: RowHolder, shown: CineHomeModel.Row) {
        val r = holder.r
        val row = shown.row
        r.cineRowTitle.setTextColor(s.text)
        r.cineRowTitle.text = if (shown.live) ctx.getString(R.string.cine_favorites_live) else row.title
        r.cineRowTitle.visibility = if (row.customize) View.GONE else View.VISIBLE
        val hint = when {
            row.customize -> ctx.getString(R.string.cine_customize)
            row.cards.isEmpty() -> row.emptyText
            else -> null
        }
        r.cineRowHint.visibility = if (hint == null) View.GONE else View.VISIBLE
        r.cineRowHint.text = hint.orEmpty()
        if (hint != null) s.outline(r.cineRowHint)
        r.cineRowHint.setOnClickListener { if (row.customize) host.customize() }
        r.cineRowCards.visibility = if (row.cards.isEmpty()) View.GONE else View.VISIBLE
        holder.cards.row = shown
        holder.cards.submitList(row.cards)
    }

    private fun cardWidth(s: CineStyle, poster: Boolean): Int {
        val n = when (density) {
            CardDensity.COMPACT -> if (poster) 8 else 5
            CardDensity.STANDARD -> if (poster) 7 else 4
            CardDensity.EXPANDED -> if (poster) 5 else 3
        }
        val room = (b.root.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels) - 2 * s.dp(48)
        return (room - (n - 1) * s.dp(14)) / n
    }

    private inner class CardHolder(val c: ItemCineCardBinding) : RecyclerView.ViewHolder(c.root)

    private inner class Cards : ListAdapter<HomeCard, CardHolder>(CardDiff) {
        var row: CineHomeModel.Row? = null
            set(value) {
                val was = field?.let(::poster)
                field = value
                @Suppress("NotifyDataSetChanged")
                if (was != null && was != value?.let(::poster)) notifyDataSetChanged()
            }

        fun keyAt(position: Int): String? = currentList.getOrNull(position)?.let(CineHomeModel::keyOf)

        private fun poster(r: CineHomeModel.Row) = !r.live && r.row.style == HomeLayout.Style.POSTER

        override fun getItemViewType(position: Int) = if (row?.let(::poster) == true) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
            val c = ItemCineCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            val s = style ?: return CardHolder(c)
            val poster = viewType == 1
            val w = cardWidth(s, poster)
            c.root.layoutParams = c.root.layoutParams.apply { width = w }
            c.cineCardFrame.layoutParams = c.cineCardFrame.layoutParams.apply { width = w; height = if (poster) w * 3 / 2 else w * 9 / 16 }
            s.card(c.cineCardFrame)
            s.progress(c.cineCardProgress)
            c.cineCardTitle.setTextColor(s.text)
            c.cineCardLine.setTextColor(s.textMuted)
            c.cineCardFallback.setTextColor(s.textSoft)
            s.lift(c.cineCardFrame)
            return CardHolder(c)
        }

        override fun onBindViewHolder(holder: CardHolder, position: Int) {
            val s = style ?: return
            val shown = row ?: return
            val c = holder.c
            val card = getItem(position)
            val hit = card.hit
            val name = CineHomeModel.titleOf(card)
            // A live channel leads with what is on; its name goes under it.
            val (title, line) = when {
                hit is SearchHit.Channel -> (card.line?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.cine_no_info)) to name
                hit is SearchHit.Program && hit.kind == SearchHit.Kind.ON_NOW -> name to hit.channelName
                card.remainingMs != null -> name to listOfNotNull(card.line?.takeIf { it.isNotBlank() }, CineHomeModel.remaining(card.remainingMs)).joinToString("  ·  ")
                else -> name to (card.line?.takeIf { it.isNotBlank() } ?: SearchHitUi.detailOf(ctx, hit))
            }
            c.cineCardTitle.text = title
            c.cineCardLine.text = line
            val words = when (hit) {
                is SearchHit.Channel -> hit.title
                is SearchHit.Program -> hit.channelName
                else -> name
            }
            c.cineCardFallback.text = words
            c.cineCardFrame.contentDescription = listOf(title, line).filter { it.isNotBlank() }.joinToString(", ")
            val badge = when {
                hit is SearchHit.Recording && hit.recording.status == "RECORDING" -> "REC"
                hit is SearchHit.Program && hit.kind == SearchHit.Kind.ON_NOW -> "LIVE"
                else -> null
            }
            c.cineCardBadge.text = badge
            c.cineCardBadge.visibility = if (badge == null) View.GONE else View.VISIBLE
            val done = card.progress ?: card.airProgress
            c.cineCardProgress.visibility = if (done == null) View.GONE else View.VISIBLE
            c.cineCardProgress.progress = done ?: 0
            c.cineCardFrame.background = s.tint(words)
            picture(s, c, SearchHitUi.imageOf(hit), logo = hit is SearchHit.Channel || hit is SearchHit.Program)
            c.cineCardFrame.setOnClickListener { host.open(card) }
            c.cineCardFrame.setOnLongClickListener { host.cardMenu(shown.row, card); true }
        }

        private fun picture(s: CineStyle, c: ItemCineCardBinding, url: String?, logo: Boolean) {
            val image = c.cineCardImage
            c.cineCardFallback.visibility = View.VISIBLE
            val pad = if (logo) s.dp(26) else 0
            image.setPadding(pad, pad * 2 / 3, pad, pad * 2 / 3)
            image.scaleType = if (logo) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            if (url.isNullOrBlank()) { Glide.with(image).clear(image); return }
            Glide.with(image).load(url).format(if (logo) DecodeFormat.PREFER_ARGB_8888 else DecodeFormat.PREFER_RGB_565)
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirst: Boolean) = false
                    override fun onResourceReady(d: Drawable, model: Any, target: Target<Drawable>?, source: com.bumptech.glide.load.DataSource, isFirst: Boolean): Boolean {
                        c.cineCardFallback.visibility = View.INVISIBLE
                        return false
                    }
                }).into(image)
        }
    }

    companion object { private const val HOME = "home" }
}
