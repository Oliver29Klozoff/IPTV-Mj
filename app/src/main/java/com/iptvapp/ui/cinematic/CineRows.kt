package com.iptvapp.ui.cinematic

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
import com.iptvapp.ui.search.SearchHitUi

/**
 * What the Cinematic Home is made of: the title to carry on with, then the rows. On a TV CineHome
 * puts them over a picture and moves the remote through them; a phone's Home tab lists them as they
 * are, the title with its picture behind it ([ownPicture]).
 */
class CineRows(
    private val ctx: Context,
    private val host: Host,
    private val ownPicture: Boolean,
    private val listWidth: () -> Int,
) : ListAdapter<CineRows.Item, RecyclerView.ViewHolder>(ItemDiff) {

    interface Host {
        fun resume(card: HomeCard)
        fun open(card: HomeCard)
        fun cardMenu(row: HomeRow, card: HomeCard)
        fun guide()
        fun customize()
        /** A wide picture for [card] when the provider has one. Asked once per title shown. */
        fun backdrop(card: HomeCard, ready: (String) -> Unit)
    }

    private val pool = RecyclerView.RecycledViewPool()
    private var list: RecyclerView? = null
    var style: CineStyle? = null
        private set
    private var density = CardDensity.STANDARD

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { list = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { if (list === recyclerView) list = null }

    fun style(s: CineStyle, density: CardDensity) {
        style = s
        this.density = density
        redraw()
    }

    fun submit(home: CineHomeModel.Home, done: () -> Unit = {}) =
        submitList(listOf<Item>(Item.Top(home.hero)) + home.rows.map { Item.Line(it) }) { done() }

    /** New colours, sizes or screen width: every card is made again. */
    fun redraw() {
        if (style == null) return
        pool.clear()
        val at = list ?: return
        // New holders too, so no row keeps cards of the old size.
        at.adapter = null
        at.recycledViewPool.clear()
        at.adapter = this
    }

    /** The card holding [view], by [CineHomeModel.keyOf]. */
    fun keyOf(view: View): String? {
        val cards = generateSequence(view.parent) { it.parent }.filterIsInstance<RecyclerView>().firstOrNull() ?: return null
        val holder = cards.findContainingViewHolder(view) ?: return null
        return (cards.adapter as? Cards)?.keyAt(holder.bindingAdapterPosition)
    }

    sealed class Item {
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

    override fun getItemViewType(position: Int) = if (getItem(position) is Item.Top) TOP else LINE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TOP) HeroHolder(ItemCineHeroBinding.inflate(inflater, parent, false))
        else RowHolder(ItemCineRowBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val s = style ?: return
        when (val item = getItem(position)) {
            is Item.Top -> bindHero(s, (holder as HeroHolder).h, item.hero)
            is Item.Line -> bindRow(s, holder as RowHolder, item.row)
        }
    }

    private fun bindHero(s: CineStyle, h: ItemCineHeroBinding, hero: CineHomeModel.Hero) {
        if (ownPicture) heroPicture(s, h, hero)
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

    /** The picture behind the title itself, for a list with nothing behind it. */
    private fun heroPicture(s: CineStyle, h: ItemCineHeroBinding, hero: CineHomeModel.Hero) {
        val back = h.root.background as? CineBackdrop ?: CineBackdrop(1f).also { h.root.background = it }
        back.color = s.theme.backgroundColor
        val card = hero.card?.takeIf { hero.kind == CineHomeModel.HeroKind.RESUME }
        val key = card?.let(CineHomeModel::keyOf)
        if (h.root.getTag(R.id.cine_picture_of) == key) return
        h.root.setTag(R.id.cine_picture_of, key)
        back.load(h.root, card?.let { SearchHitUi.imageOf(it.hit) })
        if (card != null) host.backdrop(card) { url -> if (h.root.getTag(R.id.cine_picture_of) == key) back.load(h.root, url) }
    }

    /** Back here, or the title didn't open: the button says what it does again. */
    fun resumeReady() {
        ((list?.findViewHolderForAdapterPosition(0) as? HeroHolder)?.h?.btnCineMain)?.let {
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

    /** As many across as the card size says, or as a narrow screen has room for (then part of the next one shows). */
    private fun cardWidth(s: CineStyle, poster: Boolean): Int {
        val wanted = when (density) {
            CardDensity.COMPACT -> if (poster) 8 else 5
            CardDensity.STANDARD -> if (poster) 7 else 4
            CardDensity.EXPANDED -> if (poster) 5 else 3
        }
        val gap = s.dp(14)
        val side = ctx.resources.getDimensionPixelSize(R.dimen.cine_home_side)
        val room = (listWidth().takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels) - 2 * side
        val least = s.dp(when (density) { CardDensity.COMPACT -> 0.85f; CardDensity.STANDARD -> 1f; CardDensity.EXPANDED -> 1.25f } * (if (poster) 104 else 158))
        val fit = ((room + gap) / (least + gap)).coerceAtLeast(1)
        return if (fit >= wanted) (room - (wanted - 1) * gap) / wanted else ((room - fit * gap) / (fit + 0.35f)).toInt()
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

    private companion object { const val TOP = 0; const val LINE = 1 }
}
