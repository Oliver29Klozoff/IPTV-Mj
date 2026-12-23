package com.iptvapp.ui.cinematic

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.iptvapp.R
import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.remote.CarBoxPairing
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.CineNavBar.Place
import com.iptvapp.ui.guide.EpgTimelineActivity
import com.iptvapp.ui.guide.GuidePreview
import com.iptvapp.ui.home.CategoryAdapter
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Cinematic's own frame on a phone: where it is used, what plays and what doesn't, and the way around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-420dpi")
class CinePhoneTest {
    @get:Rule val screens = ScreenRule()
    private val opened = ArrayList<RealScreens>()

    private fun phone(size: String = "phone", mode: InterfaceMode = InterfaceMode.CINEMATIC): RealScreens {
        PhoneTour.become(size)
        return RealScreens(screens, mode, touch = true).also { opened += it }
    }

    @After fun clean() {
        opened.forEach { it.close() }
        PhoneTour.become("phone")
    }

    private fun HomeActivity.v(id: Int): View = findViewById(id)
    private val HomeActivity.tabs: TabLayout get() = findViewById(R.id.tabLayout)
    private val HomeActivity.list: RecyclerView get() = findViewById(R.id.rvChannels)
    private val HomeActivity.nav: CineNavBar get() = findViewById(R.id.cineNav)
    private val HomeActivity.titles: List<String> get() = (v(R.id.cineTitles) as android.view.ViewGroup).let { g -> (0 until g.childCount).map { (g.getChildAt(it) as TextView).text.toString() } }
    private val HomeActivity.player: Player? get() = phoneHost.player
    private fun HomeActivity.shown(vararg ids: Int) = ids.filter { v(it).isShown }.map { resources.getResourceEntryName(it) }
    private fun RealScreens.home(intent: Intent = Intent(app, HomeActivity::class.java)) = open(HomeActivity::class.java, intent).also { settle(50) }
    private fun RealScreens.go(a: HomeActivity, p: Place) { a.nav.onPick(p); settle(30) }
    private fun RealScreens.tab(a: HomeActivity, t: Int) { a.tabs.getTabAt(t)!!.select(); settle(30) }
    private fun RealScreens.back(a: HomeActivity) { a.onBackPressedDispatcher.onBackPressed(); settle(30) }
    private fun next(a: HomeActivity) = shadowOf(a).nextStartedActivityForResult?.intent ?: shadowOf(a).nextStartedActivity
    private fun drain(a: HomeActivity) { while (next(a) != null) Unit }

    // ── Where it is used ──

    @Test fun `A phone is told from a car box by the shape its screen has by nature`() {
        val app = phone().app
        assertTrue(CinePhone.isPhone(app))
        PhoneTour.become("side")
        assertTrue("a turned phone is still a phone", CinePhone.isPhone(app))
        org.robolectric.RuntimeEnvironment.setQualifiers("w853dp-h480dp-land-hdpi")
        PhoneTour.turn(android.view.Surface.ROTATION_0)
        assertFalse("a car box's screen is wide", CinePhone.isPhone(app))
        org.robolectric.RuntimeEnvironment.setQualifiers("w960dp-h540dp-land-television-xhdpi-notouch-dpad")
        PhoneTour.turn(android.view.Surface.ROTATION_90)
        assertFalse("a TV is no phone, whichever way its picture is turned", CinePhone.isPhone(app))
        org.robolectric.RuntimeEnvironment.setQualifiers("+normal")
        PhoneTour.become("phone")
        CarBoxPairing.setEnabled(app, true)
        try { assertFalse("said to be a car box", CinePhone.isPhone(app)) } finally { CarBoxPairing.setEnabled(app, false) }
    }

    /**
     * v8.64 crashed as it opened on real phones: a screen asks this before it has a context of its
     * own (attachBaseContext), and a system service made then asks the screen, which has nothing to
     * answer with. Robolectric attaches screens differently, so it is set up here as Android does it.
     */
    @Test fun `Asked by a screen that is only just being made`() {
        val app = phone().app
        val base = app.createConfigurationContext(android.content.res.Configuration())
        val screen = android.app.Activity()
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(base, "setOuterContext", org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.content.Context::class.java, screen))
        assertTrue(CinePhone.isPhone(base))
        org.robolectric.RuntimeEnvironment.setQualifiers("w853dp-h480dp-land-hdpi")
        PhoneTour.turn(android.view.Surface.ROTATION_0)
        assertFalse(CinePhone.isPhone(base))
    }

    @Test fun `Classic keeps its own home, and a switch back brings all of it`() {
        val r = phone(mode = InterfaceMode.CLASSIC)
        val a = r.home()
        assertNull(a.phone)
        assertNull(a.findViewById<View>(R.id.cineNav))
        assertTrue(a.tabs.isShown)
        assertTrue(a.v(R.id.miniPlayerContainer).isShown)
        // To Cinematic and back, with the same home open the whole time.
        fun switchTo(mode: InterfaceMode): HomeActivity {
            runBlocking {
                r.app.prefs.setInterfaceMode(mode)
                kotlinx.coroutines.withTimeout(5_000) { while (r.app.prefs.interfaceModeNow() != mode) kotlinx.coroutines.delay(20) }
            }
            return r.home()
        }
        val cine = switchTo(InterfaceMode.CINEMATIC)
        assertNotNull(cine.phone)
        assertFalse(cine.tabs.isShown)
        val classic = switchTo(InterfaceMode.CLASSIC)
        assertNull(classic.phone)
        assertTrue(classic.tabs.isShown)
        assertEquals(classic.getColor(R.color.oled_cyan_primary), a.getColor(R.color.oled_cyan_primary))
    }

    @Test fun `A car box in Cinematic keeps the frame it has`() = phone().run {
        org.robolectric.RuntimeEnvironment.setQualifiers("w853dp-h480dp-land-hdpi")
        PhoneTour.turn(android.view.Surface.ROTATION_0)
        val a = home()
        assertNull(a.phone)
        assertNull(a.findViewById<View>(R.id.cineNav))
        assertNotNull(a.findViewById<View>(R.id.landBtnHome))
        assertNotNull(a.findViewById<View>(R.id.miniPlayerContainer))
    }

    // ── What plays ──

    @Test fun `Nothing plays until a channel is picked, then it follows along, and stops for good`() = phone().run {
        val a = home()
        assertEquals(0, a.player!!.mediaItemCount)
        assertEquals(emptyList<String>(), a.shown(R.id.miniPlayerContainer, R.id.cineDock))
        go(a, Place.LIVE)
        assertEquals("favorites first for someone who has some", HomeActivity.TAB_FAVORITES, a.tabs.selectedTabPosition)
        assertEquals(listOf("miniPlayerContainer", "cineStageArt", "btnCineStagePlay"), a.shown(R.id.miniPlayerContainer, R.id.cineStageArt, R.id.btnCineStagePlay))
        assertEquals("only shown, not tuned", 0, a.player!!.mediaItemCount)
        assertEquals("City News 24", (a.v(R.id.tvMiniChannelName) as TextView).text.toString())

        a.list.getChildAt(1).performClick()
        settle(20)
        val item = a.player!!.currentMediaItem
        assertNotNull(item)
        assertEquals("Sports One", (a.v(R.id.tvMiniChannelName) as TextView).text.toString())
        assertEquals(emptyList<String>(), a.shown(R.id.cineStageArt, R.id.btnCineStagePlay))
        val stage = a.v(R.id.miniPlayerView) as PlayerView
        val dock = a.v(R.id.cineDockView) as PlayerView
        assertTrue(stage.player === a.player && dock.player == null)

        // Elsewhere: small, on the same player, with nothing tuned again.
        for (p in listOf(Place.MOVIES, Place.HOME, Place.MORE)) {
            go(a, p)
            assertEquals("$p", listOf("cineDock"), a.shown(R.id.cineDock, R.id.miniPlayerContainer))
            assertTrue("$p", dock.player === a.player && stage.player == null)
            assertTrue("$p", a.player!!.currentMediaItem === item)
        }
        go(a, Place.LIVE)
        assertTrue(stage.player === a.player && dock.player == null)
        assertTrue(a.player!!.currentMediaItem === item)

        go(a, Place.HOME)
        a.v(R.id.btnCineDockClose).performClick()
        settle(10)
        assertEquals(0, a.player!!.mediaItemCount)
        assertFalse(a.v(R.id.cineDock).isShown)
    }

    @Test fun `The guide opens over the playing channel, whose picture moves into it and back`() = phone().run {
        val a = home()
        go(a, Place.LIVE)
        a.list.getChildAt(1).performClick()
        settle(20)
        val item = a.player!!.currentMediaItem
        assertEquals(-1 to 101, a.previewChannel)
        GuidePreview.start(a)
        GuidePreview.place(android.graphics.Rect(0, 0, 1078, 606))
        val views = ArrayList<PlayerView>()
        fun walk(v: View) { if (v is PlayerView) views += v else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView)
        val on = views.single { it.player != null }
        assertTrue(on.player === a.player)
        assertEquals(1078 to 606, on.layoutParams.width to on.layoutParams.height)
        GuidePreview.end(a)
        settle(5)
        assertTrue((a.v(R.id.miniPlayerView) as PlayerView).player === a.player)
        assertTrue("never tuned again", a.player!!.currentMediaItem === item)
    }

    @Test fun `After something else was watched full screen, the old channel stays off`() = phone().run {
        val c = screens.track(Robolectric.buildActivity(HomeActivity::class.java)).setup()
        val a = c.get()
        settle(50)
        go(a, Place.LIVE)
        a.list.getChildAt(1).performClick()
        settle(20)
        assertTrue(a.phoneHost.playing)
        c.pause().stop()
        open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java).putExtra("stream_url", "${provider.address}/movie/none").putExtra("stream_title", "A movie").putExtra("is_vod", true))
        c.start().resume()
        settle(20)
        assertFalse(a.phoneHost.playing)
        // Only gone for a moment (another app): it carries on.
        a.phoneHost.playHere()
        settle(20)
        c.pause().stop().start().resume()
        settle(20)
        assertTrue(a.phoneHost.playing)
    }

    // ── The way around ──

    @Test fun `The five places, and Back through them`() = phone().run {
        val a = home()
        drain(a)
        assertEquals(Place.HOME, a.nav.current)
        assertEquals(listOf("MKTV"), a.titles)
        go(a, Place.MOVIES)
        assertEquals(listOf("Movies", "Series"), a.titles)
        assertEquals(Place.MOVIES, a.nav.current)
        go(a, Place.GUIDE)
        assertEquals(EpgTimelineActivity::class.java.name, next(a)?.component?.className)
        go(a, Place.MORE)
        assertTrue(a.v(R.id.cineMore).isShown)
        assertEquals(Place.MORE, a.nav.current)
        back(a)
        assertFalse(a.v(R.id.cineMore).isShown)
        assertEquals("More was over Movies", Place.MOVIES, a.nav.current)
        back(a)
        assertEquals(Place.HOME, a.nav.current)
        assertFalse(a.isFinishing)
        back(a)
        assertTrue("Back on the first screen leaves MKTV, as in Classic", a.isFinishing)
    }

    @Test fun `Everything Classic has is somewhere under More, and Back returns there`() = phone().run {
        val a = home()
        drain(a)
        fun pick(label: String) {
            go(a, Place.MORE)
            val v = a.v(R.id.cineMoreList).text(label) ?: error("no $label under More")
            var row: View = v
            while (!row.isClickable) row = row.parent as View
            row.performClick()
            settle(10)
        }
        val screens = linkedMapOf(
            "Recordings" to "recordings.RecordingSchedulerActivity", "Movie Channels" to "moviechannels.MovieChannelsActivity", "My Channels" to "moviechannels.CustomChannelsActivity",
            "Sports" to "guide.SportsActivity", "Ask MKTV" to "concierge.ConciergeActivity", "Multi-view" to "mosaic.MosaicActivity", "Phone remote" to "remote.RemoteActivity",
            "Personalize MKTV" to "home.HomeCustomizeActivity", "Settings" to "settings.SettingsActivity", "Family Support" to "support.FamilySupportActivity")
        for ((label, screen) in screens) {
            pick(label)
            assertEquals(label, "com.iptvapp.ui.$screen", next(a)?.component?.className)
        }
        for ((label, t) in mapOf("Favorites" to HomeActivity.TAB_FAVORITES, "Series" to HomeActivity.TAB_SERIES, "Continue watching" to HomeActivity.TAB_HISTORY, "On now" to HomeActivity.TAB_GUIDE)) {
            pick(label)
            assertEquals(label, t, a.tabs.selectedTabPosition)
            assertFalse(a.v(R.id.cineMore).isShown)
            back(a)
            assertTrue("$label: Back to More", a.v(R.id.cineMore).isShown)
        }
        assertNotNull(a.v(R.id.cineMoreList).text("Refresh channels"))
    }

    @Test fun `What is switched off in Settings has no place here either, and Kids have no Settings`() = phone().run {
        runBlocking {
            app.prefs.setShowMovies(false)
            app.prefs.setActiveProfileKids(true)
        }
        settle(20)
        val a = home()
        assertTrue(a.nav.shows(Place.MOVIES))
        go(a, Place.MOVIES)
        assertEquals("only Series is left", listOf("Series"), a.titles)
        go(a, Place.MORE)
        assertNull(a.v(R.id.cineMoreList).text("Settings"))
        for (gone in listOf("Personalize MKTV", "Recordings", "Family Support")) assertNull(gone, a.v(R.id.cineMoreList).text(gone))
        runBlocking { app.prefs.setShowSeries(false) }
        settle(20)
        assertFalse(a.nav.shows(Place.MOVIES))
        assertNull(a.v(R.id.cineMoreList).text("Series"))
    }

    @Test fun `Opens where Personalize MKTV says, the guide over Home`() {
        fun start(screen: HomeLayout.StartScreen, check: RealScreens.(HomeActivity) -> Unit) = phone().run {
            runBlocking { app.prefs.setHomeLayoutJson(false, HomeLayout.toJson(HomeLayout.default().copy(start = screen))) }
            settle(10)
            val a = home(Intent(app, HomeActivity::class.java).setAction(Intent.ACTION_MAIN))
            check(a)
            screens.closeAll()
        }
        start(HomeLayout.StartScreen.GUIDE) { a ->
            assertEquals(HomeActivity.TAB_HOME, a.tabs.selectedTabPosition)
            assertTrue(generateSequence { next(a) }.any { it.component?.className == EpgTimelineActivity::class.java.name })
        }
        start(HomeLayout.StartScreen.LIVE) { a ->
            assertEquals(HomeActivity.TAB_LIVE, a.tabs.selectedTabPosition)
            assertTrue("asked to open on Live TV: it plays", a.phoneHost.playing)
            go(a, Place.HOME)
            back(a)
            assertEquals("Back is to where it opened", HomeActivity.TAB_LIVE, a.tabs.selectedTabPosition)
        }
        start(HomeLayout.StartScreen.MOVIES) { a ->
            assertEquals(HomeActivity.TAB_MOVIES, a.tabs.selectedTabPosition)
            assertFalse(a.phoneHost.playing)
        }
    }

    @Test fun `From the guide's bar to another place`() = phone().run {
        val g = open(EpgTimelineActivity::class.java).also { settle(40) }
        val nav = g.findViewById<CineNavBar>(R.id.cineNav)
        assertEquals(Place.GUIDE, nav.current)
        nav.onPick(Place.MOVIES)
        val intent = shadowOf(g).nextStartedActivity
        assertTrue(g.isFinishing)
        assertEquals(HomeActivity::class.java.name, intent.component?.className)
        val a = home(intent)
        assertEquals(HomeActivity.TAB_MOVIES, a.tabs.selectedTabPosition)
        assertFalse("used once", a.intent.hasExtra(HomeActivity.EXTRA_PLACE))
    }

    @Test fun `Easy Mode's buttons still open one place, and Back goes straight back to it`() = phone().run {
        com.iptvapp.data.easy.EasyMode.setOn(app, true)
        try {
            val a = home(Intent(app, HomeActivity::class.java).putExtra(com.iptvapp.data.easy.EasyMode.EXTRA_PHONE_TAB, HomeActivity.TAB_MOVIES))
            assertEquals(HomeActivity.TAB_MOVIES, a.tabs.selectedTabPosition)
            back(a)
            assertTrue(a.isFinishing)
        } finally { com.iptvapp.data.easy.EasyMode.setOn(app, false) }
    }

    // ── Movies and Series ──

    @Test fun `Movies leads with what was started, and a category opens as a wall of posters`() = phone().run {
        val a = home()
        go(a, Place.MOVIES)
        val hero = a.list.getChildAt(0)
        assertEquals("The Long Tide", (hero.findViewById<TextView>(R.id.cineHeroTitle)).text.toString())
        assertEquals("Resume", (hero.findViewById<TextView>(R.id.btnCineMain)).text.toString())
        assertNotNull(a.list.text("All categories"))
        a.list.text("Drama")!!.performClick()
        settle(30)
        assertEquals(listOf("Drama"), a.titles)
        assertTrue(a.v(R.id.btnVodSort).isShown)
        val titles = (a.list.adapter as CinePosterAdapter).currentList.map { CineHomeModel.titleOf(it) }
        assertEquals(setOf("The Long Tide", "Copper Canyon", "Saltwater", "North by Rail"), titles.toSet())
        back(a)
        assertEquals("back to the rows", listOf("Movies", "Series"), a.titles)
        assertFalse(a.v(R.id.btnVodSort).isShown)
        // All of them: a list to pick from, never an empty wall.
        a.list.text("All categories")!!.performClick()
        settle(10)
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(sheet.isShowing)
        assertEquals("still the rows behind it", listOf("Movies", "Series"), a.titles)
        val decor = sheet.window!!.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1080, 2340)
        decor.text("US| Drama")!!.let { row -> generateSequence(row) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick() }
        settle(30)
        assertFalse(sheet.isShowing)
        assertEquals(listOf("US| Drama"), a.titles)
        assertEquals(4, a.list.adapter!!.itemCount)
        back(a)
        // Series, from the title beside it.
        a.v(R.id.cineTitles).text("Series")!!.performClick()
        settle(30)
        assertEquals(HomeActivity.TAB_SERIES, a.tabs.selectedTabPosition)
        assertEquals("Harbor Lights", (a.list.getChildAt(0).findViewById<TextView>(R.id.cineHeroTitle)).text.toString())
    }

    @Test fun `A Kids profile sees no adult title or category in Movies`() = phone().run {
        runBlocking {
            app.db.categoryDao().upsertCategories(listOf(com.iptvapp.data.local.entities.CategoryEntity("v9", "XXX Adults", 0, "vod")))
            app.db.vodDao().upsertVod(listOf(VodEntity(990, "Not for them", null, "v9", "5", "mkv", "${System.currentTimeMillis() / 1000 + 50}"), VodEntity(991, "Adults Only", null, "v1", "5", "mkv", "${System.currentTimeMillis() / 1000 + 60}")))
            // A category whose newest are all left out still has a row: of the older ones.
            app.db.vodDao().upsertVod((0 until 30).map { VodEntity(2000 + it, "XXX $it", null, "v2", "5", "mkv", "${System.currentTimeMillis() / 1000 + 100 + it}") })
            app.prefs.setActiveProfileKids(true)
        }
        settle(20)
        try {
            val a = home()
            go(a, Place.MOVIES)
            val comedy = (a.list.adapter as CineRows).currentList.filterIsInstance<CineRows.Item.Line>().single { it.row.row.id == CinePhoneLibrary.CATEGORY + "v2" }
            assertTrue(comedy.row.row.cards.isNotEmpty())
            val rows = (a.list.adapter as CineRows).currentList
            val shown = rows.filterIsInstance<CineRows.Item.Line>().flatMap { it.row.row.cards }.map { CineHomeModel.titleOf(it) } + rows.filterIsInstance<CineRows.Item.Top>().map { it.hero.title }
            assertTrue(shown.isNotEmpty())
            assertFalse("$shown", shown.any { it == "Not for them" || it == "Adults Only" })
            assertFalse(rows.filterIsInstance<CineRows.Item.Line>().any { it.row.row.title.contains("XXX") })
        } finally {
            app.db.openHelper.writableDatabase.run { execSQL("DELETE FROM vod_streams WHERE streamId IN (990, 991) OR streamId >= 2000"); execSQL("DELETE FROM categories WHERE categoryId = 'v9'") }
        }
    }

    @Test fun `A genre's wall holds all of it, however many`() = phone().run {
        runBlocking { app.db.vodDao().upsertVod((0 until 1200).map { VodEntity(3000 + it, "Film $it", null, "v1", "5", "mkv", "$it") }) }
        try {
            val a = home()
            go(a, Place.MOVIES)
            a.list.text("Drama")!!.performClick()
            settle(40)
            assertEquals(1204, a.list.adapter!!.itemCount)
        } finally {
            app.db.openHelper.writableDatabase.execSQL("DELETE FROM vod_streams WHERE streamId >= 3000")
        }
    }

    @Test fun `Another tab and back is the same place in the list`() = phone().run {
        val a = home()
        fun top() = (a.list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition()
        go(a, Place.MOVIES)
        a.list.scrollBy(0, 1500)
        settle(5)
        val there = top()
        assertTrue("$there", there > 1)
        go(a, Place.HOME)
        assertEquals(0, top())
        a.list.scrollBy(0, 1300)
        settle(5)
        val home = top()
        assertTrue("$home", home > 0)
        go(a, Place.MOVIES)
        assertEquals(there, top())
        go(a, Place.HOME)
        assertEquals(home, top())
        go(a, Place.HOME)
        settle(20)
        assertEquals("a second tap is the top", 0, top())
    }

    @Test fun `Another provider's channels and movies, one step in at a time and back out`() = phone().run {
        PhoneTour.run { others() }
        val a = home()
        tab(a, HomeActivity.TAB_PROVIDERS)
        val choices = a.v(R.id.rvCategories) as RecyclerView
        val names = { (choices.adapter as CategoryAdapter).currentList.map { it.categoryName } }
        fun pick(at: Int) { choices.getChildAt(at).performClick(); settle(30) }
        assertEquals(listOf("★ Favorites", "Second Live (3)"), names())
        assertFalse("there is something to pick", a.v(R.id.tvCineEmpty).isShown)
        assertFalse(a.v(R.id.btnCineBack).isShown)
        pick(1)
        assertTrue("${names()}", names().single().contains("Mixed"))
        assertTrue(a.v(R.id.btnCineBack).isShown)
        pick(0)
        assertEquals(3, a.list.adapter!!.itemCount)
        // Back: its categories, the providers, and only then Home.
        back(a)
        back(a)
        assertEquals(2, names().size)
        assertFalse(a.v(R.id.btnCineBack).isShown)
        // Movies and series: the providers are there at once, not after a second tap.
        a.v(R.id.btnProvidersModeMovies).performClick()
        settle(30)
        assertEquals("${names()}", 2, names().size)
        pick(1)
        pick(0)
        // Two headings, for the favorite and for the rest.
        assertEquals(5, a.list.adapter!!.itemCount)
    }

    // ── A turned phone ──

    @Test fun `Turning the phone changes nothing but the layout`() = phone().run {
        var c = screens.track(Robolectric.buildActivity(HomeActivity::class.java)).setup()
        settle(50)
        go(c.get(), Place.MOVIES)
        c.get().list.text("Drama")!!.performClick()
        settle(30)
        fun turn(size: String): HomeActivity {
            PhoneTour.become(size)
            c = c.configurationChange(android.content.res.Configuration(app.resources.configuration)).visible()
            settle(50)
            return c.get()
        }
        var a = turn("side")
        assertEquals(android.content.res.Configuration.ORIENTATION_LANDSCAPE, a.resources.configuration.orientation)
        assertEquals(android.widget.LinearLayout.VERTICAL, a.nav.orientation)
        assertEquals(HomeActivity.TAB_MOVIES, a.tabs.selectedTabPosition)
        assertEquals(listOf("Drama"), a.titles)
        assertEquals("nothing started by itself", 0, a.player!!.mediaItemCount)
        go(a, Place.MORE)
        a = turn("phone")
        assertTrue(a.v(R.id.cineMore).isShown)
        assertEquals(Place.MORE, a.nav.current)
        go(a, Place.LIVE)
        a.list.getChildAt(1).performClick()
        settle(20)
        a = turn("side")
        assertTrue("the channel carries on", a.phoneHost.playing)
        assertEquals("Sports One", (a.v(R.id.tvMiniChannelName) as TextView).text.toString())
        assertTrue(a.v(R.id.miniPlayerContainer).isShown)
    }

    @Test fun `The player's top row has two lines upright and one turned`() = phone().run {
        val p = open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java).putExtra("stream_url", "${provider.address}/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102))
        val bar = p.findViewById<android.widget.LinearLayout>(R.id.osdTopBar)
        val count = { v: android.view.ViewGroup -> var n = 0; fun walk(x: View) { n++; if (x is android.view.ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }; walk(v); n }
        assertEquals(2, bar.childCount)
        val views = count(bar)
        p.onConfigurationChanged(android.content.res.Configuration(p.resources.configuration).apply { orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE })
        assertEquals(5, bar.childCount)
        assertEquals("every button is still there", views - 1, count(bar))
        p.onConfigurationChanged(android.content.res.Configuration(p.resources.configuration).apply { orientation = android.content.res.Configuration.ORIENTATION_PORTRAIT })
        assertEquals(2, bar.childCount)
        assertEquals(views, count(bar))
    }

    // ── What a row says ──

    @Test fun `What is on, read from the lists' own line`() {
        assertEquals(CineChannelRow.Airing("Rivers of Ice", 41, "Sunday Table"), CineChannelRow.read("NOW: Rivers of Ice (41m)  •  NEXT: Sunday Table"))
        assertEquals(CineChannelRow.Airing("Rivers of Ice", null, "Sunday Table"), CineChannelRow.read("NOW: Rivers of Ice   NEXT: Sunday Table"))
        assertEquals(CineChannelRow.Airing("Law & Order (1990)", 5, null), CineChannelRow.read("NOW: Law & Order (1990) (5m)"))
        assertEquals(CineChannelRow.Airing("A Movie (90m)", null, null).now, "A Movie (90m)")
        for (nothing in listOf(null, "", "—", "Guide loading...")) assertEquals(CineChannelRow.Airing(null, null, null), CineChannelRow.read(nothing))
    }

    @Test fun `A channel leads with what is on, and one without a logo shows its name`() = phone().run {
        val a = home()
        tab(a, HomeActivity.TAB_FAVORITES)
        val rows = (0 until a.list.childCount).map { a.list.getChildAt(it) }
        val kitchen = rows.first { it.findViewById<TextView>(R.id.tvChannelName).text.toString() == "Kitchen TV" }
        assertTrue(kitchen.findViewById<View>(R.id.tvCineLogoWords).isShown)
        assertFalse(kitchen.findViewById<TextView>(R.id.tvEpgNow).text.startsWith("NOW"))
        assertTrue(kitchen.findViewById<TextView>(R.id.tvEpgNext).text.contains("min left"))
        assertTrue(kitchen.findViewById<android.widget.ProgressBar>(R.id.epgProgressBar).isShown)
        assertTrue(kitchen.contentDescription.startsWith("Kitchen TV, "))
    }

    private fun View.text(text: String): View? {
        if (this is TextView && this.text.toString() == text) return this
        if (this is android.view.ViewGroup) for (i in 0 until childCount) getChildAt(i).text(text)?.let { return it }
        return null
    }
}
