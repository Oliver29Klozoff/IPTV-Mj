package com.iptvapp.ui.cinematic

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Parcelable
import android.util.SparseArray
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.iptvapp.R
import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.local.dao.InProgressSeriesRow
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.databinding.ItemCineCardBinding
import com.iptvapp.ui.home.HomeViewModel
import com.iptvapp.ui.search.SearchHitUi
import com.iptvapp.util.GenreBuckets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Movies and Series on a phone in Cinematic: a title on top with its picture, then rows of posters
 * (carry on, favorites, new, every category or genre). A row's title, a chip or the category list
 * opens all of it as a wall of posters. What is shown comes from the same lists as Classic's tabs,
 * so hidden series, English only and a Kids profile's limits apply here too.
 */
class CinePhoneLibrary(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val vm: HomeViewModel,
    private val repository: XtreamRepository,
    private val list: RecyclerView,
    private val rows: CineRows,
    private val host: Host,
) {
    enum class Kind { MOVIES, SERIES }

    interface Host {
        fun open(card: HomeCard)
        fun cardMenu(card: HomeCard)
        /** [title] null: the rows; otherwise what the wall of posters shows. */
        fun showing(kind: Kind, title: String?)
        /** The rows, or the wall, have nothing in them (true), or do again. */
        fun empty(kind: Kind, none: Boolean)
    }

    /** What is open on each side, kept while MKTV runs, a turned phone included. */
    class State {
        val open = HashMap<Kind, CineRows.Chip>()
        val scroll = HashMap<String, SparseArray<Parcelable>>()
    }

    var state = State()
    private var kind: Kind? = null
    private var job: Job? = null
    private var rowsOf: Kind? = null
    private val wall = CinePosterAdapter(ctx, { host.open(it) }, { host.cardMenu(it) }) { list.width }

    /** Whether [which] loads one group at a time (Roost), so what is listed is only what was opened or loaded. */
    fun byGroup(which: Kind) = vm.loadsByGroup.value && (if (which == Kind.MOVIES) vm.vodCategories.value else vm.seriesGroups.value).isNotEmpty()

    val isOpen: Boolean get() = kind?.let { it in state.open } == true

    fun show(which: Kind) {
        kind = which
        val open = state.open[which]
        host.showing(which, open?.label)
        host.empty(which, false)
        job?.cancel()
        if (open == null) showRows(which) else showWall(which, open)
    }

    fun leave() {
        keepScroll()
        kind = null
        job?.cancel()
    }

    /** Back from a wall of posters to the rows. */
    fun back(): Boolean {
        val which = kind ?: return false
        if (which !in state.open) return false
        state.scroll.remove(scrollKey())
        state.open.remove(which)
        show(which)
        return true
    }

    fun open(what: CineRows.Chip) {
        val which = kind ?: return
        keepScroll()
        state.open[which] = what
        state.scroll.remove(scrollKey())
        show(which)
    }

    fun style(s: CineStyle) = wall.style(s)

    private fun scrollKey() = "$kind:${kind?.let { state.open[it]?.id }}"
    fun keepScroll() { if (kind != null && list.childCount > 0) state.scroll[scrollKey()] = SparseArray<Parcelable>().also(list::saveHierarchyState) }
    /** The list's own way of it: the place waits until there is something in the list again. */
    private fun restoreScroll() { state.scroll[scrollKey()]?.let(list::restoreHierarchyState) }

    private fun attach(adapter: RecyclerView.Adapter<*>, columns: Int) {
        if (list.adapter !== adapter) list.adapter = adapter
        val now = list.layoutManager
        if (columns == 1) { if (now is GridLayoutManager || now == null) list.layoutManager = LinearLayoutManager(ctx) }
        else if ((now as? GridLayoutManager)?.spanCount != columns) list.layoutManager = GridLayoutManager(ctx, columns)
        restoreScroll()
    }

    // ── The rows ──

    @OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    private fun showRows(which: Kind) {
        // Movies and Series share the rows: the other's go first. Its own stay until there are newer ones.
        if (rowsOf != which) rows.submitList(emptyList())
        rowsOf = which
        attach(rows, 1)
        job = scope.launch {
            if (which == Kind.MOVIES) {
                combine(vm.vodCategories, vm.continueWatching, vm.watchHistoryVod, repository.getRecentlyAddedVod(), repository.favoriteMovies()) { cats, going, seen, new, fav ->
                    Movies(cats.map { it.categoryId to it.categoryName }, going, seen.isNotEmpty(), new, fav.take(ROW * 2))
                }.combine(vm.loadsByGroup) { m, _ -> m }.collectLatest { m ->
                    // A catalog download writes in bursts: once it pauses, not on every one.
                    delay(SETTLE_MS)
                    val top = listOfNotNull(
                        row(HomeLayout.Builtin.CONTINUE.id, ctx.getString(R.string.cine_continue), m.going.map(::movie)),
                        row(FAVORITES, ctx.getString(R.string.cp_favorites), m.favorites.map(::movie)),
                        row(NEW, ctx.getString(R.string.cp_recently_added), m.new.map(::movie)),
                    )
                    val chips = listOf(CineRows.Chip(ALL, ctx.getString(R.string.cp_all_categories)), CineRows.Chip(FAVORITES, ctx.getString(R.string.cp_favorites))) +
                        seenChips(m.seen) + GenreBuckets.presentBuckets(m.categories.map { listOf(it.second) }).map { CineRows.Chip(GENRE + it, it) }
                    // The first screenful at once, the rest of the categories right after.
                    val made = ArrayList<HomeRow>()
                    for ((i, c) in m.categories.take(MOST_ROWS).withIndex()) {
                        val cards = repository.movieRow(c.first, ROW).map(::movie)
                        row(CATEGORY + c.first, c.second, cards)?.let { made += it }
                        if (i == 4) submit(which, top + made, chips)
                    }
                    submit(which, top + made, chips)
                }
            } else {
                vm.ensureSeriesCatalog()
                combine(vm.series, vm.inProgressSeries, vm.watchHistoryEpisodes) { all, going, seen -> Triple(all, going, seen.isNotEmpty()) }
                    .combine(combine(vm.loadsByGroup, vm.seriesGroups) { on, groups -> on && groups.isNotEmpty() }.distinctUntilChanged()) { s, _ -> s }.collectLatest { (all, going, seen) ->
                    delay(SETTLE_MS)
                    val (made, chips) = withContext(Dispatchers.Default) {
                        val byGenre = LinkedHashMap<String, MutableList<SeriesEntity>>()
                        for (s in all) for (g in buckets(s)) byGenre.getOrPut(g) { ArrayList() }.let { if (it.size < ROW) it += s }
                        val present = GenreBuckets.presentBuckets(all.map { it.genre?.split(",").orEmpty() })
                        listOfNotNull(
                            row(HomeLayout.Builtin.CONTINUE.id, ctx.getString(R.string.cine_continue), going.map(::episode)),
                            row(FAVORITES, ctx.getString(R.string.cp_favorites), all.filter { it.isFavorite }.take(ROW * 2).map(::series)),
                        ) + present.mapNotNull { g -> row(GENRE + g, g, byGenre[g].orEmpty().map(::series)) }.ifEmpty { listOfNotNull(row(EVERY, ctx.getString(R.string.cp_series), all.take(ROW * 3).map(::series))) } to
                            (listOf(CineRows.Chip(ALL, ctx.getString(R.string.cp_all_categories)), CineRows.Chip(FAVORITES, ctx.getString(R.string.cp_favorites))) + seenChips(seen) + present.map { CineRows.Chip(GENRE + it, it) })
                    }
                    submit(which, made, chips)
                }
            }
        }
    }

    private class Movies(val categories: List<Pair<String, String>>, val going: List<VodEntity>, val seen: Boolean, val new: List<VodEntity>, val favorites: List<VodEntity>)

    private fun submit(which: Kind, made: List<HomeRow>, chips: List<CineRows.Chip>) {
        if (kind != which || isOpen) return
        // The newest with a picture leads; favorites are the viewer's own and don't.
        val hero = CineHomeModel.featured(made.filter { it.id != FAVORITES }.ifEmpty { made }) { !SearchHitUi.imageOf(it.hit).isNullOrBlank() }
        host.empty(which, hero == null)
        if (hero == null) { rows.submitList(emptyList()); return }
        val shown = made.mapNotNull { r ->
            // What the top already offers isn't repeated under it.
            if (r.id == HomeLayout.Builtin.CONTINUE.id && hero.kind == CineHomeModel.HeroKind.RESUME) r.copy(cards = r.cards.filter { it !== hero.card }).takeIf { it.cards.isNotEmpty() } else r
        }
        rows.submitLibrary(hero, chips, shown, if (byGroup(which)) com.iptvapp.ui.home.LibraryGroups.note(which == Kind.MOVIES) else null)
    }

    private fun seenChips(seen: Boolean) = if (!seen) emptyList() else listOf(CineRows.Chip(BECAUSE, ctx.getString(R.string.cp_because)), CineRows.Chip(WATCHED, ctx.getString(R.string.cp_watched)))

    private fun row(id: String, title: String, cards: List<HomeCard>): HomeRow? =
        if (cards.isEmpty()) null else HomeRow(null, cards, id = id, title = title, style = HomeLayout.Style.POSTER)

    fun opens(row: HomeRow) = row.id != HomeLayout.Builtin.CONTINUE.id

    // ── A wall of posters ──

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun showWall(which: Kind, what: CineRows.Chip) {
        wall.submitList(emptyList())
        if (what.id.startsWith(CATEGORY)) vm.openGroup(if (which == Kind.MOVIES) "vod" else "series", what.id.removePrefix(CATEGORY))
        val columns = wall.columns()
        attach(wall, columns)
        job = scope.launch {
            val source: Flow<List<HomeCard>> = if (which == Kind.MOVIES) {
                combine(movies(what.id), vm.vodSort) { all, _ -> vm.applyVodSort(all).map(::movie) }
            } else {
                vm.ensureSeriesCatalog()
                combine(vm.series, vm.watchHistoryEpisodes, vm.seriesSort) { all, seen, _ ->
                    vm.applySeriesSort(withContext(Dispatchers.Default) { pick(what.id, all, seen.map { it.seriesId }.toSet()) }).map(::series)
                }
            }
            source.collectLatest { cards ->
                if (kind != which || state.open[which]?.id != what.id) return@collectLatest
                wall.submitList(cards)
                // Room for the first read before calling it empty.
                if (cards.isEmpty()) delay(700L)
                host.empty(which, cards.isEmpty())
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun movies(id: String): Flow<List<VodEntity>> = when {
        id == FAVORITES -> repository.favoriteMovies()
        id == WATCHED -> vm.watchHistoryVod
        id == BECAUSE -> combine(vm.watchHistoryVod, repository.getAllVod()) { seen, all -> vm.computeBecauseYouWatchedVod(seen, all) }
        id == NEW -> repository.getRecentlyAddedVod()
        id.startsWith(GENRE) -> vm.vodCategories.map { cats ->
            val genre = id.removePrefix(GENRE)
            cats.filter { genre in GenreBuckets.bucketsFor(listOf(it.categoryName)) }.map { it.categoryId }
        }.distinctUntilChanged().flatMapLatest(repository::moviesIn)
        id.startsWith(CATEGORY) -> repository.moviesIn(listOf(id.removePrefix(CATEGORY)))
        else -> repository.getAllVod()
    }

    private fun pick(id: String, all: List<SeriesEntity>, seen: Set<Int>): List<SeriesEntity> = when {
        id == FAVORITES -> all.filter { it.isFavorite }
        id == WATCHED -> all.filter { it.seriesId in seen }
        id == BECAUSE -> vm.computeBecauseYouWatchedSeries().map { it.seriesId }.toSet().let { ids -> all.filter { it.seriesId in ids } }
        id.startsWith(GENRE) -> id.removePrefix(GENRE).let { g -> all.filter { g in buckets(it) } }
        id.startsWith(CATEGORY) -> id.removePrefix(CATEGORY).let { c -> all.filter { it.categoryId == c } }
        else -> all
    }

    private fun buckets(s: SeriesEntity) = GenreBuckets.bucketsFor(s.genre?.split(",").orEmpty())

    /** Everything there is to open, for the category list. */
    fun choices(): List<CineSheet.Choice> {
        val which = kind ?: return emptyList()
        val now = state.open[which]?.id
        fun choice(id: String, label: String) = CineSheet.Choice(id, label, chosen = id == now)
        val seen = if (which == Kind.MOVIES) vm.watchHistoryVod.value.isNotEmpty() else vm.watchHistoryEpisodes.value.isNotEmpty()
        val own = listOf(choice(FAVORITES, ctx.getString(R.string.cp_favorites))) + seenChips(seen).map { choice(it.id, it.label) }
        return own + if (which == Kind.MOVIES) listOf(choice(NEW, ctx.getString(R.string.cp_recently_added))) + vm.vodCategories.value.let { cats ->
            CineSheet.underHeadings(cats.map { choice(CATEGORY + it.categoryId, it.categoryName) },
                vm.groupHeadings.value.above(cats.map { com.iptvapp.data.repository.GroupHeadings.Group(-1, "vod", it.categoryId) }))
        }
        else listOf(choice(EVERY, ctx.getString(R.string.cp_series))) + GenreBuckets.presentBuckets(vm.series.value.map { it.genre?.split(",").orEmpty() }).map { choice(GENRE + it, it) } +
            // Roost's groups, whose shows load when one is opened.
            (if (vm.loadsByGroup.value) vm.seriesGroups.value else emptyList()).let { groups ->
                CineSheet.underHeadings(groups.map { choice(CATEGORY + it.categoryId, it.categoryName) },
                    vm.groupHeadings.value.above(groups.map { com.iptvapp.data.repository.GroupHeadings.Group(-1, "series", it.categoryId) }))
            }
    }

    private fun movie(v: VodEntity) = HomeCard(SearchHit.Movie(v, null, null), line = rating(v.rating), progress = percent(v.watchedMs, v.durationMs),
        remainingMs = (v.durationMs - v.watchedMs).takeIf { v.watchedMs > 0 && it > 0 })
    private fun series(s: SeriesEntity) = HomeCard(SearchHit.Series(s, null, null), line = rating(s.rating) ?: s.genre?.substringBefore(',')?.trim())
    private fun episode(r: InProgressSeriesRow) = HomeCard(SearchHit.Episode(SearchHit.Series(r.series, null, null), r.lastSeason, r.lastEpisode, ""),
        line = "S${r.lastSeason} E${r.lastEpisode}", progress = percent(r.lastEpisodeWatchedMs, r.lastEpisodeDurationMs) ?: 0,
        remainingMs = (r.lastEpisodeDurationMs - r.lastEpisodeWatchedMs).takeIf { it > 0 })

    private fun rating(r: String?) = r?.trim()?.takeIf { it.isNotEmpty() && it.toFloatOrNull() != 0f }?.let { "★ $it" }
    private fun percent(at: Long, of: Long): Int? = if (at <= 0 || of <= 0) null else (at * 100 / of).toInt().coerceIn(1, 100).takeIf { it < 95 }

    companion object {
        const val ALL = "all"
        const val EVERY = "every"
        const val FAVORITES = "favorites"
        const val WATCHED = "watched"
        const val BECAUSE = "because"
        const val NEW = "new"
        const val GENRE = "g:"
        const val CATEGORY = "c:"
        private const val ROW = 18
        private const val MOST_ROWS = 40
        private const val SETTLE_MS = 120L
    }
}

/** A wall of posters, three or more across, with the title and rating under each. */
class CinePosterAdapter(
    private val ctx: Context, private val open: (HomeCard) -> Unit, private val hold: (HomeCard) -> Unit, private val width: () -> Int,
) : ListAdapter<HomeCard, CinePosterAdapter.Holder>(Diff) {
    class Holder(val c: ItemCineCardBinding) : RecyclerView.ViewHolder(c.root)
    private var style: CineStyle? = null

    init { stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY }

    @Suppress("NotifyDataSetChanged")
    fun style(s: CineStyle) { style = s; notifyDataSetChanged() }

    private fun room() = width().takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
    fun columns(): Int = (room() / (122 * ctx.resources.displayMetrics.density)).toInt().coerceAtLeast(3)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = ItemCineCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val s = style ?: CinePhone.style(ctx)
        val gap = s.dp(7)
        val w = room() / columns() - 2 * gap
        c.root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(gap, s.dp(4), gap, s.dp(8)) }
        c.cineCardFrame.layoutParams = c.cineCardFrame.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT; height = w * 3 / 2 }
        s.card(c.cineCardFrame)
        s.progress(c.cineCardProgress)
        c.cineCardTitle.setTextColor(s.text)
        c.cineCardTitle.textSize = 14f
        c.cineCardLine.setTextColor(s.textMuted)
        c.cineCardLine.textSize = 13f
        c.cineCardFallback.setTextColor(s.textSoft)
        c.cineCardFallback.textSize = 15f
        return Holder(c)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val s = style ?: CinePhone.style(ctx)
        val c = holder.c
        val card = getItem(position)
        val name = CineHomeModel.titleOf(card)
        c.cineCardTitle.text = name
        c.cineCardLine.text = card.line.orEmpty()
        c.cineCardFallback.text = name
        c.cineCardFallback.visibility = View.VISIBLE
        c.cineCardFrame.background = s.tint(name)
        c.cineCardFrame.contentDescription = listOfNotNull(name, card.line).joinToString(", ")
        c.cineCardProgress.visibility = if (card.progress == null) View.GONE else View.VISIBLE
        c.cineCardProgress.progress = card.progress ?: 0
        val fav = (card.hit as? SearchHit.Movie)?.vod?.isFavorite == true || (card.hit as? SearchHit.Series)?.series?.isFavorite == true
        c.cineCardBadge.text = "★"
        c.cineCardBadge.visibility = if (fav) View.VISIBLE else View.GONE
        c.cineCardFrame.setOnClickListener { open(card) }
        c.cineCardFrame.setOnLongClickListener { hold(card); true }
        val image = c.cineCardImage
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        val url = SearchHitUi.imageOf(card.hit)
        if (url.isNullOrBlank()) { Glide.with(image).clear(image); return }
        Glide.with(image).load(url).format(DecodeFormat.PREFER_RGB_565).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirst: Boolean) = false
            override fun onResourceReady(d: Drawable, model: Any, target: Target<Drawable>?, source: DataSource, isFirst: Boolean): Boolean { c.cineCardFallback.visibility = View.INVISIBLE; return false }
        }).into(image)
    }

    private object Diff : DiffUtil.ItemCallback<HomeCard>() {
        override fun areItemsTheSame(a: HomeCard, b: HomeCard) = CineHomeModel.keyOf(a) == CineHomeModel.keyOf(b)
        override fun areContentsTheSame(a: HomeCard, b: HomeCard) = a == b
    }
}
