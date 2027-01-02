package com.iptvapp.ui.home

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.iptvapp.R
import com.iptvapp.data.home.HomeCard
import com.iptvapp.databinding.ActivityHomeBinding
import com.iptvapp.ui.cinematic.CineArt
import com.iptvapp.ui.cinematic.CineChannelRow
import com.iptvapp.ui.cinematic.CineNavBar
import com.iptvapp.ui.cinematic.CinePhone
import com.iptvapp.ui.cinematic.CinePhoneLibrary
import com.iptvapp.ui.cinematic.CinePhoneMore
import com.iptvapp.ui.cinematic.CineRows
import com.iptvapp.ui.cinematic.CineSheet
import com.iptvapp.ui.cinematic.CineStyle
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_CATEGORIES
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_FAVORITES
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_GUIDE
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_HISTORY
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_HOME
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_LIVE
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_MOVIES
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_PROVIDERS
import com.iptvapp.ui.home.HomeActivity.Companion.TAB_SERIES
import com.iptvapp.util.RackAccent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The frame around HomeActivity's lists on a phone in Cinematic (layout-mcc862-mnc862/activity_home):
 * the bar with Home, Live TV, Guide, Movies and More, the title over the picture, Live TV's stage and
 * the small player that carries a channel along. The lists themselves, and what a tap on a row does,
 * are the ones Classic's tabs have; its hidden TabLayout still says which one is showing.
 *
 * Nothing here starts a channel. One the viewer started stays on the one mini player HomeActivity
 * has: on Live TV's stage, in the small player elsewhere, in the guide's corner while that is open.
 */
class CinePhoneHome(private val a: HomeActivity, private val b: ActivityHomeBinding, private val vm: HomeViewModel, private val host: Host) {

    /** What the frame asks of HomeActivity. */
    interface Host {
        val player: Player?
        /** The channel on the stage was started by the viewer and is playing, or about to. */
        val playing: Boolean
        /** Only its sound is on (AudioOnlyService). */
        val listening: Boolean
        /** Provider (-1: the main one) and id of the channel on the stage; null: none yet. */
        val channel: Pair<Int, Int>?
        fun playHere()
        fun stop()
        fun fullScreen()
        fun guide()
        fun openCard(card: HomeCard)
        fun playCard(card: HomeCard)
        fun cardMenu(card: HomeCard)
        fun pick(id: String)
        fun pickCategory(row: LiveCategoryRow)
        /** Into a provider's categories or channels, which Back comes out of. */
        val insideProvider: Boolean
        fun outOfProvider()
        /** A picture for a program, null for a Kids profile or when there is none. */
        suspend fun art(title: String): CineArt.Art?
        fun moreItems(style: CineStyle): MoreItems
        fun rows(host: CineRows.Host): CineRows
    }

    class MoreItems(val watch: List<CinePhoneMore.Tile>, val tools: List<CinePhoneMore.Line>, val app: List<CinePhoneMore.Line>, val status: suspend () -> CharSequence?)

    /** Where the viewer is, kept by the ViewModel so turning the phone changes nothing. */
    class State {
        var more = false
        /** This tab was opened from More: Back goes there. */
        var fromMore = false
        var liveTab = -1
        var libraryTab = TAB_MOVIES
        var startTab = TAB_HOME
        val library = CinePhoneLibrary.State()
        val scroll = HashMap<String, android.util.SparseArray<Parcelable>>()
    }

    private val state = vm.phoneState
    private var tab = TAB_HOME
    private var style: CineStyle = CineStyle(a, a.prefs.baseThemeNow(), RackAccent.now(a.prefs))
    private val more = CinePhoneMore(b.cineMoreList!!)
    private val stage: PlayerView get() = b.miniPlayerView
    private val dock: PlayerView get() = b.cineDockView!!
    private var showing: PlayerView? = null
    private val shown = HashSet<Int>()
    private val wide get() = a.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private val libraryRows: CineRows = host.rows(object : CineRows.Host {
        override fun resume(card: HomeCard) = host.playCard(card)
        override fun open(card: HomeCard) = host.openCard(card)
        override fun cardMenu(row: com.iptvapp.data.home.HomeRow, card: HomeCard) = host.cardMenu(card)
        override fun guide() = host.guide()
        override fun customize() {}
        override fun backdrop(card: HomeCard, ready: (String) -> Unit) = wide(card, ready)
        override fun details(card: HomeCard, ready: (CineArt.Details) -> Unit) = details(card.hit, ready)
        override fun trailer(id: String) = this@CinePhoneHome.trailer(id)
        override fun opens(row: com.iptvapp.data.home.HomeRow) = library.opens(row)
        override fun openRow(row: com.iptvapp.data.home.HomeRow) = library.open(CineRows.Chip(row.id, row.title))
        override fun chip(id: String) = chipPicked(id)
    })
    private val library: CinePhoneLibrary = CinePhoneLibrary(a, a.lifecycleScope, vm, a.repository, b.rvChannels, libraryRows, object : CinePhoneLibrary.Host {
        override fun open(card: HomeCard) = host.openCard(card)
        override fun cardMenu(card: HomeCard) = host.cardMenu(card)
        override fun showing(kind: CinePhoneLibrary.Kind, title: String?) { titles(); layTop() }
        override fun empty(kind: CinePhoneLibrary.Kind, none: Boolean) = say(
            if (!none) null else if (library.isOpen) R.string.cp_empty_category else if (library.byGroup(kind)) R.string.cp_empty_groups else if (kind == CinePhoneLibrary.Kind.MOVIES) R.string.cp_empty_movies else R.string.cp_empty_series)
    }).also { it.state = state.library }

    // ── Places ──

    private val liveTabs = listOf(TAB_FAVORITES, TAB_LIVE, TAB_CATEGORIES, TAB_PROVIDERS)
    private fun live(t: Int) = t in liveTabs

    private fun place(t: Int): CineNavBar.Place = when {
        state.more -> CineNavBar.Place.MORE
        t == TAB_HOME -> CineNavBar.Place.HOME
        live(t) -> CineNavBar.Place.LIVE
        t == TAB_MOVIES || t == TAB_SERIES -> CineNavBar.Place.MOVIES
        t == TAB_GUIDE -> CineNavBar.Place.GUIDE
        else -> CineNavBar.Place.MORE
    }

    /** One of the five places, from the bar here or on the guide. */
    fun go(p: CineNavBar.Place) {
        state.fromMore = false
        when (p) {
            CineNavBar.Place.HOME -> select(TAB_HOME)
            // Favorites first for someone who has any; after that, the one used last.
            CineNavBar.Place.LIVE -> select(state.liveTab.takeIf { it >= 0 && it !in hidden } ?: if (hasFavorites) TAB_FAVORITES else TAB_LIVE)
            CineNavBar.Place.GUIDE -> host.guide()
            CineNavBar.Place.MOVIES -> select(state.libraryTab.takeIf { it !in hidden } ?: if (TAB_MOVIES !in hidden) TAB_MOVIES else TAB_SERIES)
            CineNavBar.Place.MORE -> openMore()
        }
    }

    fun select(t: Int, fromMore: Boolean = false) {
        val open = state.more
        if (open) closeMore()
        state.fromMore = fromMore
        if (b.tabLayout.selectedTabPosition != t) b.tabLayout.getTabAt(t)?.select()
        // Already here: back to the top of it, as a second tap on a tab does everywhere.
        else if (!open) { if (t == TAB_PROVIDERS && host.insideProvider) host.outOfProvider() else if (!library.back()) b.rvChannels.smoothScrollToPosition(0) }
        else entered(t)
    }

    private var hasFavorites = false
    private var hidden: Set<Int> = emptySet()

    /** Movies, Series, Continue watching and Providers as switched on or off in Settings. */
    fun tabShown(index: Int, show: Boolean) {
        hidden = if (show) hidden - index else hidden + index
        val nav = b.cineNav!!
        val movies = TAB_MOVIES !in hidden
        val series = TAB_SERIES !in hidden
        if (movies || !series) nav.show(CineNavBar.Place.MOVIES, movies)
        else nav.show(CineNavBar.Place.MOVIES, true, R.string.cp_series, R.drawable.ic_cp_series)
        titles()
        segments()
        if (state.more) fillMore()
    }
    fun isHidden(index: Int) = index in hidden

    /** Before HomeActivity fills the list for [t]. */
    fun leaving(t: Int) {
        if (t == TAB_MOVIES || t == TAB_SERIES) library.leave() else keep(t)
    }

    /** HomeActivity has put [t]'s list up. */
    fun entered(t: Int) {
        tab = t
        if (live(t)) state.liveTab = t
        if (t == TAB_MOVIES || t == TAB_SERIES) state.libraryTab = t
        b.cineNav!!.current = place(t)
        b.cineCategoryRow!!.visibility = if (t == TAB_LIVE || t == TAB_CATEGORIES || t == TAB_PROVIDERS) View.VISIBLE else View.GONE
        b.btnCineCategories!!.visibility = if (t == TAB_LIVE) View.VISIBLE else View.GONE
        (b.rvCategories.layoutParams as ViewGroup.MarginLayoutParams).marginStart = if (t == TAB_LIVE) 0 else dp(16)
        if (t != TAB_FAVORITES) b.genreFilterScroll?.visibility = View.GONE
        b.swipeRefreshChannels?.isEnabled = t == TAB_FAVORITES
        b.cineRowsBar!!.setExpanded(true, false)
        say(null)
        when (t) {
            TAB_MOVIES -> library.show(CinePhoneLibrary.Kind.MOVIES)
            TAB_SERIES -> library.show(CinePhoneLibrary.Kind.SERIES)
            else -> {
                if (b.rvChannels.layoutManager is androidx.recyclerview.widget.GridLayoutManager) b.rvChannels.layoutManager = LinearLayoutManager(a)
                b.rvChannels.adapter?.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
                state.scroll["tab$t"]?.let(b.rvChannels::restoreHierarchyState)
            }
        }
        titles()
        segments()
        layTop()
        placePlayer()
        watchEmpty()
    }

    fun keepPlace() {
        if (tab == TAB_MOVIES || tab == TAB_SERIES) library.keepScroll() else keep(tab)
    }

    private fun keep(t: Int) {
        if (b.rvChannels.childCount > 0) state.scroll["tab$t"] = android.util.SparseArray<Parcelable>().also(b.rvChannels::saveHierarchyState)
    }

    /** True: Back was used here. False: it leaves Home. */
    fun back(): Boolean {
        if (state.more) { closeMore(); entered(tab); return true }
        if (library.back()) return true
        if (tab == TAB_PROVIDERS && host.insideProvider) { host.outOfProvider(); return true }
        if (state.fromMore) { openMore(); return true }
        if (tab != state.startTab) { select(state.startTab); return true }
        return false
    }

    // ── The title bar ──

    private fun titles() {
        val row = b.cineTitles!!
        row.removeAllViews()
        val open = if (tab == TAB_MOVIES || tab == TAB_SERIES) state.library.open[if (tab == TAB_MOVIES) CinePhoneLibrary.Kind.MOVIES else CinePhoneLibrary.Kind.SERIES] else null
        fun title(text: CharSequence, on: Boolean, pick: (() -> Unit)?) = row.addView(TextView(a).apply {
            this.text = text
            textSize = if (a.resources.getDimension(R.dimen.cp_bar) < dp(52)) 20f else 23f
            typeface = ResourcesCompat.getFont(a, R.font.barlow_semibold)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(if (on) style.text else ColorUtils.setAlphaComponent(style.text, 0x99))
            setShadowLayer(6f, 0f, 1f, 0x80000000.toInt())
            setPadding(0, 0, dp(18), 0)
            if (pick != null) {
                setOnClickListener { pick() }
                isFocusable = true
                isSelected = on
                contentDescription = text
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val back = !state.more && (open != null || tab == TAB_HISTORY || tab == TAB_GUIDE || state.fromMore || tab == TAB_PROVIDERS && host.insideProvider)
        b.btnCineBack!!.visibility = if (back) View.VISIBLE else View.GONE
        row.setPaddingRelative(if (back) 0 else dp(16), 0, 0, 0)
        when {
            state.more -> title(a.getString(R.string.cine_more), true, null)
            open != null -> title(open.label, true, null)
            tab == TAB_HOME -> title("MKTV", true, null)
            tab == TAB_GUIDE -> title(a.getString(R.string.cp_on_now), true, null)
            tab == TAB_HISTORY -> title(a.getString(R.string.cp_history), true, null)
            tab == TAB_MOVIES || tab == TAB_SERIES -> {
                if (TAB_MOVIES !in hidden) title(a.getString(R.string.cp_movies), tab == TAB_MOVIES) { select(TAB_MOVIES, state.fromMore) }
                if (TAB_SERIES !in hidden) title(a.getString(R.string.cp_series), tab == TAB_SERIES) { select(TAB_SERIES, state.fromMore) }
            }
            else -> title(a.getString(R.string.cp_live), true, null)
        }
        b.btnVodSort?.visibility = if (open != null && !state.more) View.VISIBLE else View.GONE
    }

    /** The picture runs up behind the title bar on Home, Movies and Live TV; other lists start under it. */
    private fun layTop() {
        val pictureUp = !state.more && (tab == TAB_HOME || (tab == TAB_MOVIES || tab == TAB_SERIES) && !library.isOpen || live(tab) && !wide)
        b.cineTopSpace!!.visibility = if (pictureUp) View.GONE else View.VISIBLE
        shadeTop()
    }

    /** Clear over a picture, solid once the list has gone up behind it. */
    private fun shadeTop() {
        val bar = b.topBar
        val overPicture = !state.more && b.cineTopSpace!!.visibility == View.GONE && !live(tab)
        val alpha = if (!overPicture) (if (live(tab) && !state.more && !wide) 0f else 1f) else {
            val first = b.rvChannels.getChildAt(0)
            when {
                first == null -> 0f
                b.rvChannels.getChildAdapterPosition(first) > 0 -> 1f
                else -> (-first.top / (first.height - bar.height).coerceAtLeast(1).toFloat() * 1.6f - 0.35f).coerceIn(0f, 1f)
            }
        }
        val color = ColorUtils.setAlphaComponent(style.theme.backgroundColor, (alpha * 245).toInt())
        if (bar.tag != color) { bar.tag = color; bar.setBackgroundColor(color) }
    }

    /** Favorites, all channels, kept categories and other providers: one tap from each other. */
    private fun segments() {
        val row = b.cineSegments!!
        b.cineSegmentScroll!!.visibility = if (live(tab)) View.VISIBLE else View.GONE
        if (!live(tab)) return
        val names = mapOf(TAB_FAVORITES to R.string.cp_favorites, TAB_LIVE to R.string.cp_all_channels, TAB_CATEGORIES to R.string.cp_my_categories, TAB_PROVIDERS to R.string.cp_providers)
        row.removeAllViews()
        for (t in liveTabs) if (t !in hidden) row.addView(TextView(a).apply {
            setText(names.getValue(t))
            textSize = 15f
            typeface = ResourcesCompat.getFont(a, R.font.barlow_semibold)
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0)
            setTextColor(if (t == tab) style.text else style.textMuted)
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(if (t == tab) 0x26FFFFFF else 0) }
            isSelected = t == tab
            isFocusable = true
            setOnClickListener { select(t, state.fromMore) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, a.resources.getDimensionPixelSize(R.dimen.cp_chip)).apply { marginEnd = dp(4) })
        // The chosen one whole, also at the far end of a narrow phone.
        b.cineSegmentScroll!!.let { scroll -> scroll.post { row.children.firstOrNull { it.isSelected }?.let { scroll.scrollTo((it.right + row.paddingEnd - scroll.width).coerceAtLeast(0), 0) } } }
    }

    // ── Categories ──

    private fun chipPicked(id: String) {
        if (id == CinePhoneLibrary.ALL) {
            CineSheet.show(a, style, a.getString(R.string.cp_all_categories), a.getString(R.string.cp_find_category), library.choices()) { library.open(CineRows.Chip(it.id, it.label)) }
            return
        }
        val label = library.choices().firstOrNull { it.id == id }?.label ?: id.substringAfter(':')
        library.open(CineRows.Chip(id, label))
    }

    private fun categories() {
        val kept = vm.combinedFavoriteLiveCategories.value.map { it.favoriteKey }.toSet()
        val now = vm.selectedCombinedCategoryRow()?.id
        val all = vm.combinedLiveCategories.value
        CineSheet.show(a, style, a.getString(R.string.cp_all_categories), a.getString(R.string.cp_find_category),
            CineSheet.underHeadings(all.map { CineSheet.Choice(it.id, it.name, chosen = it.id == now, marked = it.favoriteKey in kept) },
                vm.groupHeadings.value.above(all.map { com.iptvapp.data.repository.GroupHeadings.Group(it.serverIndex, "live", it.category?.categoryId ?: it.mergedCategoryId, it.favoriteKey in kept) })),
            onHold = { c -> all.firstOrNull { it.id == c.id }?.let { vm.toggleCombinedCategoryFavorite(it); android.widget.Toast.makeText(a, "Category favorite updated", android.widget.Toast.LENGTH_SHORT).show() }; true },
        ) { c -> all.firstOrNull { it.id == c.id }?.let(host::pickCategory) }
    }

    /** The chosen category's chip, in sight. */
    fun showCategory(position: Int) { if (position >= 0) b.rvCategories.post { b.rvCategories.smoothScrollToPosition(position) } }

    // ── The player: on the stage, or small ──

    private var art: Job? = null
    private var airing: Job? = null
    private var artFor: String? = null

    /** The channel, whether it plays, or where the viewer is has changed. */
    fun placePlayer() {
        val onStage = live(tab) && !state.more
        val channel = host.channel
        val playing = host.playing
        b.miniPlayerContainer.visibility = if (onStage) View.VISIBLE else View.GONE
        b.miniInfoStrip?.visibility = if (onStage) View.VISIBLE else View.GONE
        b.cineDock!!.visibility = if (playing && !onStage) View.VISIBLE else View.GONE
        if (!previewing) show(if (!playing) stage else if (onStage) stage else dock)
        val idle = !playing
        b.cineStageArt!!.visibility = if (idle) View.VISIBLE else View.GONE
        b.btnCineStagePlay!!.visibility = if (idle && channel != null && !host.listening) View.VISIBLE else View.GONE
        b.cineStageButtons!!.visibility = if (channel != null) View.VISIBLE else View.GONE
        if (channel == null) {
            b.tvCineNowTitle!!.visibility = View.GONE
            b.tvCineNowMeta!!.setText(R.string.cp_pick_channel_detail)
            b.tvCineNowMeta!!.visibility = View.VISIBLE
        }
        // Room under a list for the small player, which floats over it on a phone turned sideways.
        b.rvChannels.setPadding(0, b.rvChannels.paddingTop, 0, dp(if (wide && b.cineDock!!.visibility == View.VISIBLE) 82 else 12))
    }

    private fun show(on: PlayerView) {
        val player = host.player
        if (showing === on && on.player === player) return
        PlayerView.switchTargetView(player ?: run { showing?.player = null; showing = on; return }, showing?.takeIf { it.player === player }, on)
        showing = on
    }

    /** A new player was made (this screen came back). */
    fun playerMade() { showing = stage; placePlayer() }

    /** What is on [host]'s channel now, for the stage and the small player. */
    fun refreshAiring() {
        val (server, id) = host.channel ?: return
        airing?.cancel()
        airing = a.lifecycleScope.launch {
            fun ms(t: Long) = if (t < 100_000_000_000L) t * 1000L else t
            val on: CineChannelRow.Airing
            var until: Long? = null
            var progress = 0
            var nextAt: Long? = null
            if (server == -1) {
                val now = vm.getCurrentProgram(id)
                val next = vm.getUpcomingPrograms(id, 1).firstOrNull()
                until = now?.let { ms(it.stopTimestamp) }
                nextAt = next?.let { ms(it.startTimestamp) }
                progress = vm.getMiniEpgProgress(id)
                on = CineChannelRow.Airing(now?.title, vm.getMiniEpgMinutesLeft(id), next?.title)
            } else {
                val e = vm.getMergedMiniEpg(server, id)
                on = CineChannelRow.read(e?.text).copy(minutesLeft = e?.minutesLeft)
                progress = e?.progress ?: 0
            }
            if (host.channel != (server to id)) return@launch
            val clock = android.text.format.DateFormat.getTimeFormat(a)
            val name = b.tvMiniChannelName.text
            b.tvCineNowTitle!!.text = on.now ?: a.getString(R.string.cine_no_info)
            b.tvCineNowTitle!!.setTextColor(if (on.now != null) style.text else style.textMuted)
            b.tvCineNowTitle!!.visibility = View.VISIBLE
            val meta = listOfNotNull(on.minutesLeft?.let { a.getString(R.string.cp_minutes_left, it) },
                on.next?.let { n -> nextAt?.let { a.getString(R.string.cp_next_at, clock.format(java.util.Date(it)), n) } ?: a.getString(R.string.cp_next, n) }).joinToString("  ·  ")
            b.tvCineNowMeta!!.text = meta
            b.tvCineNowMeta!!.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
            b.miniEpgProgress!!.progress = progress
            b.miniEpgProgress!!.visibility = if (until != null || progress > 0) View.VISIBLE else View.GONE
            b.tvCineDockTitle!!.text = on.now ?: name
            b.tvCineDockLine!!.text = if (on.now == null) "" else name
            b.tvCineDockLine!!.visibility = if (on.now == null) View.GONE else View.VISIBLE
            picture(on.now, name.toString())
        }
    }

    /** Artwork for the program while nothing plays; else the channel's logo on its own colour. */
    private fun picture(program: String?, name: String) {
        val key = "$program\u0000$name"
        if (artFor == key) return
        artFor = key
        val image = b.cineStageArt!!
        image.background = style.tint(name).apply { cornerRadius = 0f }
        art?.cancel()
        art = a.lifecycleScope.launch {
            val found = program?.let { host.art(it) }
            val url = found?.wide ?: found?.poster
            if (url != null) {
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setPadding(0, 0, 0, 0)
                Glide.with(image).load(url).format(DecodeFormat.PREFER_RGB_565).override(960, 540).dontAnimate().into(image)
            } else {
                val logo = host.channel?.let { (server, id) -> if (server == -1) vm.getChannelById(id)?.streamIcon else vm.getMergedChannelByIndexAndId(server, id)?.streamIcon }
                if (logo.isNullOrBlank()) { Glide.with(image).clear(image); return@launch }
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                val side = b.miniPlayerContainer.width / 4
                image.setPadding(side, b.topBar.height, side, b.topBar.height)
                Glide.with(image).load(logo).override(480, 270).dontAnimate().into(image)
            }
        }
    }

    // ── The guide over a playing channel ──

    private var preview: PlayerView? = null
    private val previewing get() = preview != null

    /** The picture exactly there on the screen, while the guide is open over this one; null: back where it was. */
    fun preview(at: Rect?) {
        if (at == null) {
            val gone = preview ?: return
            preview = null
            placePlayer()
            (gone.parent as? ViewGroup)?.removeView(gone)
            return
        }
        val root = b.root as ViewGroup
        val view = preview ?: PlayerView(a).apply { useController = false }.also { v ->
            root.addView(v, androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(at.width(), at.height()).apply { startToStart = 0; topToTop = 0 })
            v.elevation = dp(20).toFloat()
            preview = v
            show(v)
        }
        val origin = IntArray(2)
        root.getLocationOnScreen(origin)
        view.layoutParams = view.layoutParams.apply { width = at.width(); height = at.height() }
        view.translationX = (at.left - origin[0]).toFloat()
        view.translationY = (at.top - origin[1]).toFloat()
    }

    // ── More ──

    private fun openMore() {
        if (state.more) { b.cineMore!!.smoothScrollTo(0, 0); return }
        state.more = true
        state.fromMore = false
        fillMore()
        b.cineMore!!.scrollTo(0, 0)
        b.cineMore!!.visibility = View.VISIBLE
        b.cineNav!!.current = CineNavBar.Place.MORE
        titles(); layTop(); placePlayer()
    }

    private fun closeMore() {
        state.more = false
        b.cineMore!!.visibility = View.GONE
    }

    fun fillMore() {
        val items = host.moreItems(style)
        more.fill(style, items.watch, items.tools, items.app, null)
        a.lifecycleScope.launch {
            val status = items.status() ?: return@launch
            if (state.more) more.fill(style, items.watch, items.tools, items.app, status)
        }
    }

    /** After the first list is up: More again if it was open (the phone was turned). */
    fun restored() {
        if (!state.more) return
        state.more = false
        openMore()
    }

    // ── Shared ──

    fun restyle() {
        style = CineStyle(a, a.prefs.baseThemeNow(), RackAccent.now(a.prefs))
        b.cineNav!!.style(style)
        style.fill(b.btnHeroWatch!!)
        b.miniEpgProgress?.let(style::progress)
        b.syncProgressBar?.let(style::progress)
        b.tvMiniChannelName.setTextColor(style.accent.start)
        libraryRows.style(style, a.prefs.cardDensityNow())
        library.style(style)
        titles(); segments(); shadeTop()
        if (state.more) fillMore()
    }

    private fun wide(card: HomeCard, ready: (String) -> Unit) = quietly { CineArt.backdrop(a.repository, card.hit)?.let(ready) }
    private fun details(hit: com.iptvapp.data.search.SearchHit, ready: (CineArt.Details) -> Unit) = quietly { CineArt.details(a.repository, hit)?.let(ready) }
    private fun quietly(work: suspend () -> Unit) {
        a.lifecycleScope.launch { try { work() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e } }
    }
    private fun trailer(id: String) = com.iptvapp.util.Trailers.open(a, id)

    private var emptyJob: Job? = null

    /** A list that stays empty says so, and what to do about it. Movies and Series say it themselves. */
    private fun watchEmpty() {
        if (tab == TAB_HOME || tab == TAB_MOVIES || tab == TAB_SERIES) return
        if (tab == TAB_PROVIDERS && host.insideProvider != (b.btnCineBack!!.visibility == View.VISIBLE) && !state.more && !state.fromMore) b.cineTitles!!.post { titles() }
        if (tab == TAB_CATEGORIES || tab == TAB_PROVIDERS) b.cineCategoryRow!!.let { row ->
            val shown = if ((b.rvCategories.adapter?.itemCount ?: 0) > 0 && b.rvCategories.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            if (row.visibility != shown) row.post { row.visibility = shown }
        }
        val count = b.rvChannels.adapter?.itemCount ?: 0
        if (count > 0) { emptyJob?.cancel(); emptyJob = null; if (b.tvCineEmpty!!.visibility == View.VISIBLE) say(null); return }
        if (b.tvCineEmpty!!.visibility == View.VISIBLE) { if (tab == TAB_PROVIDERS) say(emptyText(tab)); return }
        if (emptyJob?.isActive == true) return
        val t = tab
        emptyJob = a.lifecycleScope.launch {
            delay(1_200L)
            if (tab != t || (b.rvChannels.adapter?.itemCount ?: 0) > 0 || vm.loading.value) return@launch
            say(emptyText(t))
        }
    }

    private fun emptyText(t: Int): Int? = when (t) {
        TAB_FAVORITES -> R.string.cp_empty_favorites
        TAB_CATEGORIES -> R.string.cp_empty_categories
        TAB_GUIDE -> R.string.cp_empty_guide
        TAB_HISTORY -> R.string.cp_empty_history
        TAB_PROVIDERS -> {
            val choices = if (b.rvCategories.visibility == View.VISIBLE) b.rvCategories.adapter?.itemCount ?: 0 else 0
            // Among the providers "★ Favorites" is always there; inside one, any category is something to pick.
            if (host.insideProvider) (if (choices > 0) null else R.string.cp_empty_category) else if (choices > 1) null else R.string.cp_empty_providers
        }
        else -> R.string.cp_empty_channels
    }

    private fun say(text: Int?) {
        val v = b.tvCineEmpty!!
        v.visibility = if (text == null) View.GONE else View.VISIBLE
        if (text != null) v.setText(text)
        // Movies and Series start behind the title bar: words with no picture over them start under it.
        val under = (tab == TAB_MOVIES || tab == TAB_SERIES) && !library.isOpen
        v.setPadding(dp(32), dp(32) + (if (under) a.resources.getDimensionPixelSize(R.dimen.cp_bar) else 0), dp(32), dp(32))
        // Nothing of a server that loads by group yet: here one is chosen.
        if (text == R.string.cp_empty_groups) v.setOnClickListener { chipPicked(CinePhoneLibrary.ALL) } else { v.setOnClickListener(null); v.isClickable = false }
    }

    // Last: everything above has to be there first.
    init {
        // An app bar keeps its colour in a drawable of its own, which ThemeEngine can't see; a plain one it themes.
        b.cineRowsBar!!.setBackgroundColor(a.getColor(R.color.rack_bg))
        b.cineNav!!.onPick = ::go
        b.btnCineBack!!.setOnClickListener { a.onBackPressedDispatcher.onBackPressed() }
        b.btnCineCategories!!.setOnClickListener { categories() }
        b.btnCineStagePlay!!.setOnClickListener { host.playHere() }
        b.cineDock!!.setOnClickListener { host.fullScreen() }
        b.btnCineDockClose!!.setOnClickListener { host.stop() }
        b.btnHeroWatch!!.setOnClickListener { host.fullScreen() }
        more.onPick = { host.pick(it) }
        b.cineStageShade!!.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xB3000000.toInt(), 0x33000000, 0, 0, 0x40000000))
        // The categories lie side by side here.
        b.rvCategories.layoutManager = LinearLayoutManager(a, LinearLayoutManager.HORIZONTAL, false)
        b.rvCategories.itemAnimator = null
        b.rvChannels.itemAnimator = null
        b.rvChannels.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = shadeTop()
        })
        b.rvChannels.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> shadeTop(); watchEmpty() }
        b.rvCategories.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (tab == TAB_PROVIDERS) watchEmpty() }
        CinePhone.keepClear(b.root)
        // Pulling down refreshes only Favorites, as in Classic; elsewhere it is just the end of the list.
        b.swipeRefreshChannels?.setProgressBackgroundColorSchemeColor(0xFF2A3135.toInt())
        quietly { hasFavorites = vm.hasFavorites() }
        restyle()
    }

    private fun dp(v: Int) = (v * a.resources.displayMetrics.density + 0.5f).toInt()
}
