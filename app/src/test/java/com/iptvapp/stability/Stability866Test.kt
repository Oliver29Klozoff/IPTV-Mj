package com.iptvapp.stability

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.ui.home.CategoryAdapter
import com.iptvapp.ui.home.CombinedFavoriteAdapter
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.HomeViewModel
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/** v8.66: a test for each defect the stability audit confirmed, on the real screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-420dpi")
class Stability866Test {
    @get:Rule val screens = ScreenRule()
    private val opened = ArrayList<RealScreens>()
    private val uncaught = java.util.Collections.synchronizedList(ArrayList<Throwable>())
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun set() { ConnectionGate.override = Connectivity.ONLINE }

    @After fun clean() {
        ConnectionGate.override = null
        opened.forEach { it.close() }
        Thread.setDefaultUncaughtExceptionHandler(before)
        PhoneTour.become("phone")
    }

    private fun phone(mode: InterfaceMode = InterfaceMode.CLASSIC): RealScreens {
        PhoneTour.become("phone")
        return RealScreens(screens, mode, touch = true).also(::ready)
    }

    private fun tv(mode: InterfaceMode = InterfaceMode.CLASSIC): RealScreens {
        PhoneTour.turn(android.view.Surface.ROTATION_0)
        RuntimeEnvironment.setQualifiers("w960dp-h540dp-land-television-xhdpi-notouch-dpad")
        return RealScreens(screens, mode).also(::ready)
    }

    private fun ready(r: RealScreens) {
        opened += r
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(r.app)
        Thread.setDefaultUncaughtExceptionHandler { _, e -> if (e.stackTrace.none { "firebase.sessions" in it.className }) uncaught += e }
    }

    private fun assertNoCrash() = assertEquals("", uncaught.joinToString("\n") { "$it\n" + it.stackTrace.take(6).joinToString("\n") })

    private fun <T : Activity> RealScreens.up(type: Class<T>, intent: Intent = Intent(app, type)): ActivityController<T> =
        screens.track(Robolectric.buildActivity(type, intent)).setup().visible().also { settle() }

    private fun Any.fieldOf(name: String) = generateSequence<Class<*>>(javaClass) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.field(name: String): T = fieldOf(name).get(this) as T
    private fun Any.put(name: String, value: Any?) = fieldOf(name).set(this, value)
    private fun Any.call(name: String, vararg args: ClassParameter<*>): Any? = ReflectionHelpers.callInstanceMethod(this, name, *args)
    private fun of(type: Class<*>, value: Any?): ClassParameter<*> = ClassParameter<Any?>(type as Class<Any?>, value)
    private val long = Long::class.javaPrimitiveType!!
    private val int = Int::class.javaPrimitiveType!!

    /** A player that goes nowhere and remembers what it was told. */
    private class Fake(var state: Int = Player.STATE_READY, var play: Boolean = true, var at: Long = 600_000L) {
        val calls = ArrayList<String>()
        val prepared get() = calls.count { it == "prepare" }
        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { me, m, a ->
            when (m.name) {
                "getCurrentPosition", "getContentPosition" -> at
                "getDuration", "getContentDuration" -> 7_200_000L
                "getPlaybackState" -> state
                "getPlayWhenReady" -> play
                "isPlaying" -> play && state == Player.STATE_READY
                "getMediaItemCount" -> 1
                "setPlayWhenReady" -> { play = a[0] as Boolean; calls += "playWhenReady=$play"; null }
                "play" -> { play = true; calls += "play"; null }
                "pause" -> { play = false; calls += "pause"; null }
                "prepare" -> { calls += "prepare"; state = Player.STATE_BUFFERING; null }
                "stop" -> { calls += "stop"; state = Player.STATE_IDLE; null }
                "setMediaItem" -> { at = (a.getOrNull(1) as? Long) ?: 0L; calls += "setMediaItem@$at"; null }
                "seekTo" -> { at = a.last() as Long; calls += "seekTo@$at"; null }
                "equals" -> me === a[0]
                "hashCode" -> System.identityHashCode(me)
                "toString" -> "Fake"
                "getApplicationLooper" -> android.os.Looper.getMainLooper()
                "getCurrentTimeline" -> androidx.media3.common.Timeline.EMPTY
                "getCurrentTracks" -> androidx.media3.common.Tracks.EMPTY
                "getVideoSize" -> androidx.media3.common.VideoSize.UNKNOWN
                "getPlaybackParameters" -> androidx.media3.common.PlaybackParameters.DEFAULT
                else -> when (m.returnType) { Boolean::class.java -> false; Int::class.java -> 0; Long::class.java -> 0L; Float::class.java -> 1f; else -> null }
            }
        } as ExoPlayer
    }

    /** Puts [fake] in [screen]'s player field and returns MKTV's own listeners, taken off the player that was there. */
    private fun RealScreens.replace(screen: Activity, field: String, fake: Fake): List<Player.Listener> {
        val was = screen.field<ExoPlayer>(field)
        val ours = if (Proxy.isProxyClass(was.javaClass)) emptyList() else was.field<Any>("listeners").field<Iterable<Any>>("listeners")
            .map { it.field<Any>("listener") }.filterIsInstance<Player.Listener>().filter { it.javaClass.name.startsWith("com.iptvapp") }
        was.release()
        settle(6)
        screen.put(field, fake.player)
        return ours
    }

    private fun error(code: Int = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) =
        androidx.media3.exoplayer.ExoPlaybackException.createForSource(java.io.IOException("cut off"), code)

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** [ms] on the clock, with other threads given time to answer. */
    private fun pass(ms: Long) = repeat((ms / 250).toInt().coerceAtLeast(1)) { idle(250); Thread.sleep(2) }

    // ── File pickers: Fire TV has none, and MKTV closed when one was asked for ──

    @Test fun `No file app on this device is said, never a crash`() = tv().run {
        runBlocking { app.prefs.clearCredentials() }
        settle(4)
        shadowOf(app).checkActivities(true)
        fun told() = ShadowToast.getTextOfLatestToast().orEmpty().contains("file", ignoreCase = true)
        val login = up(com.iptvapp.ui.login.LoginActivity::class.java).get()
        for (id in listOf(R.id.btnImportM3uFile, R.id.btnRestoreFromBackup)) {
            ShadowToast.reset()
            login.findViewById<View>(id).performClick()
            assertTrue(login.resources.getResourceEntryName(id), told())
        }
        val settings = up(com.iptvapp.ui.settings.SettingsActivity::class.java).get()
        ShadowToast.reset()
        settings.call("showRestoreDialog")
        assertTrue("restore", told())
        ShadowToast.reset()
        settings.call("backupSettings")
        settle(4)
        (ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        settle(4)
        assertTrue("backup", told())
        assertNoCrash()
    }

    // ── Leaving a screen while something of it still loads ──

    @Test fun `Movie Channels closed while its rows still look up what is on`() = phone().run {
        runBlocking {
            app.db.vodDao().upsertVod((0 until 60).map {
                com.iptvapp.data.local.entities.VodEntity(4000 + it, "Film $it (2001)", null, "v1", "7.${it % 10}", "mkv", "$it", durationMs = 5_400_000L)
            })
        }
        try {
            val c = screens.track(Robolectric.buildActivity(com.iptvapp.ui.moviechannels.MovieChannelsActivity::class.java)).setup().visible()
            val list = c.get().findViewById<RecyclerView>(R.id.rvMovieChannels)
            // Closed at the moment the rows appear, each still asking what is on.
            var n = 0
            while (list.childCount == 0 && n++ < 4000) { step() }
            assertTrue("there are channels", list.childCount > 0)
            c.pause().stop().destroy()
            settle(20)
            assertNoCrash()
        } finally { app.db.openHelper.writableDatabase.execSQL("DELETE FROM vod_streams WHERE streamId >= 4000") }
    }

    /** One thing the screen has to do, and no more. */
    private fun step() { shadowOf(android.os.Looper.getMainLooper()).let { if (it.isIdle) idle(16) else it.runOneTask() }; Thread.sleep(2) }

    private fun layOut(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 1800)
    }

    /** Android throws when a dialog is opened on a screen that is gone (Robolectric only opens it). */
    private fun RealScreens.neverOver(type: Class<out Activity>, ask: (Activity) -> Unit): String? {
        val c = up(type)
        ShadowDialog.reset()
        // It does open while the screen is there…
        ask(c.get())
        settle(20)
        val opens = ShadowDialog.getLatestDialog() != null
        ShadowDialog.getLatestDialog()?.dismiss()
        ShadowDialog.reset()
        c.pause().stop().destroy()
        if (!opens) return "${type.simpleName}: nothing to test, it never opens"
        // …and not once it has gone, at whatever point of its looking up that was.
        for (steps in 0..7) {
            val again = up(type)
            ShadowDialog.reset()
            ask(again.get())
            repeat(steps) { step() }
            if (ShadowDialog.getLatestDialog() != null) break
            again.pause().stop().destroy()
            settle(8)
            if (ShadowDialog.getLatestDialog() != null) return "${type.simpleName}: opened over a closed screen (after $steps steps)"
        }
        return null
    }

    @Test fun `No dialog opens over a screen that has been closed`() = phone().run {
        val channel = runBlocking { app.db.channelDao().getAllChannels().first().first() }
        val now = System.currentTimeMillis()
        val sql = app.db.openHelper.writableDatabase
        runBlocking { app.db.recordingDao().insert(RecordingEntity(streamId = 101, channelName = "Sports One", scheduledStartMs = now + 3_600_000L, durationMs = 3_600_000L, outputPath = "/none/x.ts", status = "SCHEDULED")) }
        val one = of(ChannelEntity::class.java, channel)
        val record = arrayOf(one, of(long, now + 3_600_000L), of(long, 1_800_000L))
        val problems = listOf(
            neverOver(HomeActivity::class.java) { it.call("showReminderDialog", one) },
            neverOver(TvHomeActivity::class.java) { it.call("showTvReminderDialog", one) },
            neverOver(com.iptvapp.ui.guide.EpgTimelineActivity::class.java) {
                sql.execSQL("DELETE FROM epg_diff_alerts")
                sql.execSQL("INSERT INTO epg_diff_alerts (streamId, serverIndex, channelName, oldTitle, newTitle, timestamp, shown) VALUES (100, -1, 'City News 24', 'Old', 'New', $now, 0)")
                it.call("showEpgDiffAlerts")
            },
            neverOver(com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java) { it.call("scheduleRecording", *record) },
            neverOver(com.iptvapp.ui.recordings.TvRecordingActivity::class.java) { it.call("scheduleRecording", *record) },
            neverOver(com.iptvapp.ui.screensaver.ScreensaverSettingsActivity::class.java) { it.call("channelsDialog") },
            neverOver(com.iptvapp.ui.settings.SettingsActivity::class.java) { it.call("showProviderHealthDialog") },
            neverOver(com.iptvapp.ui.home.HomeCustomizeActivity::class.java) {
                it.call("pickCategoryOn", of(com.iptvapp.data.home.HomeLayout.Content::class.java, com.iptvapp.data.home.HomeLayout.Content.MOVIES), of(int, -1), of(String::class.java, null), of(String::class.java, null))
            },
        )
        assertEquals("", problems.filterNotNull().joinToString("\n"))
        assertNoCrash()
    }

    // ── Reordering favorites ──

    @Test fun `Channel numbers follow a drag that ends while the list is being laid out`() = phone().run {
        val a = up(HomeActivity::class.java).get()
        a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_FAVORITES)!!.select()
        settle(40)
        val adapter = a.field<CombinedFavoriteAdapter>("combinedFavoriteAdapter")
        adapter.lcnMode = com.iptvapp.data.channel.LcnMode.SEQUENTIAL
        assertTrue("there are favorites", adapter.itemCount > 0)
        var ended = 0
        val list = RecyclerView(a)
        // Where Android ends the drag when the row being dragged is taken away (v8.04, a Pixel).
        list.layoutManager = object : LinearLayoutManager(a) {
            override fun onLayoutCompleted(state: RecyclerView.State?) {
                super.onLayoutCompleted(state)
                if (ended++ == 0) adapter.finishGroupMoveIfNeeded()
            }
        }
        list.adapter = adapter
        layOut(list)
        settle(4)
        assertTrue(ended > 0)
        assertNoCrash()
    }

    // ── No internet for a cloud answer ──

    private fun typed(v: View): EditText? = v as? EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { typed(g.getChildAt(it)) } }

    @Test fun `Joining a watch party without the internet says so`() = phone().run {
        // Nothing listens there: what no internet looks like, and nothing leaves this computer.
        com.google.firebase.auth.FirebaseAuth.getInstance().useEmulator("127.0.0.1", 9)
        val a = up(com.iptvapp.ui.settings.SettingsActivity::class.java).get()
        for (code in listOf("not/a code", "ab12cd34")) {
            ShadowDialog.reset(); ShadowToast.reset()
            a.call("showJoinWatchPartyDialog")
            val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            typed(dialog.window!!.decorView)!!.setText(code)
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            var n = 0
            while (ShadowToast.getTextOfLatestToast() == null && uncaught.isEmpty() && n++ < 100) { settle(2); Thread.sleep(50) }
            assertNoCrash()
            assertTrue("$code: ${ShadowToast.getTextOfLatestToast()}", ShadowToast.getTextOfLatestToast().orEmpty().contains("party", ignoreCase = true))
        }
    }

    @Test fun `A cast that can't be sent is said to have failed`() = phone().run {
        com.google.firebase.auth.FirebaseAuth.getInstance().useEmulator("127.0.0.1", 9)
        val relay = com.iptvapp.sync.CastRelayManager()
        val key = com.iptvapp.sync.CastBox.b64uEncode(ByteArray(32) { it.toByte() })
        fun send(scanned: String): Any? {
            val done = java.util.concurrent.atomic.AtomicReference<Any?>()
            val t = kotlin.concurrent.thread { done.set(runBlocking { runCatching { relay.send(scanned, "http://example.test/1.ts", "News") }.getOrElse { it } }) }
            var n = 0
            while (t.isAlive && n++ < 200) { settle(1); Thread.sleep(20) }
            return done.get()
        }
        assertEquals("no internet", com.iptvapp.sync.CastSendResult.SendFailed, send("abcd1234.$key"))
        assertEquals("not a code at all", com.iptvapp.sync.CastSendResult.InvalidCode, send("ab/cd.$key"))
    }

    // ── The player's recovery ──

    private fun RealScreens.movie(more: Intent.() -> Unit = {}) = up(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
        .putExtra("stream_url", provider.address + "/movie/none.mkv").putExtra("stream_title", "The Long Tide").putExtra("stream_id", 500).putExtra("is_vod", true).apply(more))

    private fun PlayerActivity.calm() {
        (call("getOfflineWaiter") as com.iptvapp.ui.player.OfflineWaiter).end()
        field<kotlinx.coroutines.Job?>("retryJob")?.cancel()
        put("retryCount", 0)
    }

    private fun PlayerActivity.said() = findViewById<TextView>(R.id.tvRetryStatus).let { if (it.visibility == View.VISIBLE) it.text.toString() else "" }

    @Test fun `A paused movie stays paused through a reconnect`() = phone().run {
        val a = movie().get()
        val fake = Fake(play = false)
        replace(a, "player", fake)
        a.calm()
        a.call("reconnectAfterNetworkChange")
        pass(8_000)
        assertEquals("it did reconnect", 1, fake.prepared)
        assertTrue("where it was: ${fake.calls}", "setMediaItem@600000" in fake.calls)
        assertFalse("nobody pressed play: ${fake.calls}", fake.play)
        // Playing, it plays on.
        fake.play = true
        a.call("reconnectAfterNetworkChange")
        pass(8_000)
        assertEquals(2, fake.prepared)
        assertTrue(fake.play)
    }

    @Test fun `A movie that breaks at the same spot each time gives up instead of reconnecting for ever`() = phone().run {
        val a = movie().get()
        val fake = Fake()
        val ours = replace(a, "player", fake)
        a.calm()
        repeat(40) {
            // It opens, plays a moment and breaks again.
            fake.state = Player.STATE_READY
            ours.forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
            pass(1_000)
            ours.forEach { it.onPlayerError(error()) }
            pass(20_000)
        }
        assertTrue("reconnected ${fake.prepared} times", fake.prepared <= 11)
        assertTrue(a.said(), a.said().contains("unavailable"))
    }

    @Test fun `Problems far apart never use up a movie's attempts`() = phone().run {
        val a = movie().get()
        val fake = Fake()
        val ours = replace(a, "player", fake)
        a.calm()
        repeat(14) {
            fake.state = Player.STATE_READY
            ours.forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
            pass(60_000)
            ours.forEach { it.onPlayerError(error()) }
            pass(5_000)
        }
        assertEquals(14, fake.prepared)
        assertFalse(a.said(), a.said().contains("unavailable"))
    }

    @Test fun `Leaving while Start Over is looking the show up opens nothing behind the scenes`() = phone().run {
        app.db.openHelper.writableDatabase.execSQL("UPDATE channels SET tvArchive = 1 WHERE streamId = 100")
        val c = up(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java).putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "City News 24").putExtra("stream_id", 100))
        val a = c.get()
        val now = System.currentTimeMillis()
        a.put("liveNowShow", PlayerActivity::class.java.declaredClasses.first { it.simpleName == "LiveShow" }.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }
            .newInstance(100, now - 1_200_000L, now + 1_200_000L, "Morning Report"))
        a.call("startOverCurrentShow")
        c.pause().stop()
        settle(20)
        assertNull("a player nobody can see", a.field<ExoPlayer?>("player"))
        c.restart().resume()
        settle(6)
        assertFalse("back on the live channel", a.field<Boolean>("isVod"))
    }

    @Test fun `A movie left paused is still paused after another app`() = phone().run {
        val c = movie()
        val a = c.get()
        replace(a, "player", Fake(play = false))
        a.calm()
        c.pause().stop()
        settle(4)
        c.restart().resume()
        settle(6)
        assertFalse("it was paused by hand", a.field<ExoPlayer>("player").playWhenReady)
        // One that was playing carries on.
        replace(a, "player", Fake(play = true))
        a.calm()
        c.pause().stop()
        settle(4)
        c.restart().resume()
        settle(6)
        assertTrue(a.field<ExoPlayer>("player").playWhenReady)
    }

    @Test fun `A movie left paused is still paused after Android closed MKTV`() = phone().run {
        for (paused in listOf(true, false)) {
            val c = movie()
            replace(c.get(), "player", Fake(play = !paused))
            c.get().calm()
            val saved = android.os.Bundle()
            c.pause().stop()
            c.saveInstanceState(saved)
            c.destroy()
            val again = screens.track(Robolectric.buildActivity(PlayerActivity::class.java, c.intent)).create(saved).start().restoreInstanceState(saved).postCreate(saved).resume().visible()
            settle(6)
            val p = again.get().field<ExoPlayer>("player")
            assertEquals(!paused, p.playWhenReady)
            assertEquals("at its place", 600_000L, p.currentPosition)
        }
    }

    @Test fun `Another provider's copy of a movie carries on where the first one stopped`() = phone().run {
        with(PhoneTour) { others() }
        provider.plays = Regex("/movie/.*")
        for (paused in listOf(false, true)) {
            val a = up(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
                .putExtra("stream_url", "http://127.0.0.1:9/movie/none.mkv").putExtra("stream_title", "Night Signal").putExtra("stream_id", 501).putExtra("is_vod", true)).get()
            val fake = Fake(at = 2_400_000L, play = !paused)
            replace(a, "player", fake)
            a.calm()
            a.call("attemptVodFailover")
            var n = 0
            while (a.field<Int>("serverIndex") == -1 && n++ < 100) settle(1)
            settle(6)
            assertEquals("it switched", 0, a.field<Int>("serverIndex"))
            assertEquals("${fake.calls}", 2_400_000L, fake.at)
            assertEquals("${fake.calls}", !paused, fake.play)
        }
    }

    // ── The small player on Home ──

    /** A movie from the small player to full screen, left there at 40 minutes, and Back. */
    private fun backFromMovie(r: RealScreens, c: ActivityController<out Activity>, paused: Boolean) = r.run {
        val a = c.get()
        settle(20)
        val fake = Fake()
        replace(a, "miniPlayer", fake)
        while (shadowOf(a).nextStartedActivityForResult != null) Unit
        a.call("openPlayer", of(String::class.java, provider.address + "/movie/none.mkv"), of(String::class.java, "The Long Tide"), of(int, 500), of(IntArray::class.java, IntArray(0)),
            of(Boolean::class.javaPrimitiveType!!, true), of(long, 60_000L), of(int, -1), of(int, -1), of(long, 0L), of(int, 0), of(String::class.java, ""), of(int, -1))
        settle(20)
        val asked = generateSequence { shadowOf(a).nextStartedActivityForResult }.first { it.intent.component?.className == PlayerActivity::class.java.name }
        c.pause().stop()
        val full = up(PlayerActivity::class.java, asked.intent)
        replace(full.get(), "player", Fake(at = 2_400_000L, play = !paused))
        full.get().finish()
        fake.calls.clear()
        c.restart()
        shadowOf(a).receiveResult(asked.intent, Activity.RESULT_OK, shadowOf(full.get()).resultIntent)
        c.resume()
        settle(10)
        assertTrue("a movie, not a channel", a.field("currentMiniIsVod"))
        assertEquals("where it was left: ${fake.calls}", 2_400_000L, fake.at)
        assertEquals("${fake.calls}", !paused, fake.play)
        assertTrue(fake.prepared > 0)
        // Another screen and back, twice: still as it was.
        repeat(2) {
            c.pause().stop()
            assertFalse("out of sight it plays (paused=$paused, round $it): ${fake.calls}", fake.play)
            c.restart().resume()
            settle(4)
            assertEquals("after another screen: ${fake.calls}", !paused, fake.play)
        }
    }

    @Test fun `Back from a movie on the phone`() = phone().run { for (p in listOf(false, true)) backFromMovie(this, up(HomeActivity::class.java), p) }
    @Test fun `Back from a movie on the TV`() = tv().run { for (p in listOf(false, true)) backFromMovie(this, up(TvHomeActivity::class.java), p) }

    @Test fun `The phone's small player picks a movie up where it was after another screen`() = phone().run {
        val c = up(HomeActivity::class.java)
        settle(20)
        val fake = Fake()
        replace(c.get(), "miniPlayer", fake)
        c.get().put("currentMiniUrl", provider.address + "/movie/none.mkv")
        c.get().put("currentMiniIsVod", true)
        c.pause().stop()
        fake.calls.clear()
        fake.state = Player.STATE_IDLE
        c.restart().resume()
        settle(6)
        assertEquals("${fake.calls}", 600_000L, fake.at)
        assertTrue("${fake.calls}", fake.prepared > 0 && fake.play)
    }

    private fun smallPlayer(r: RealScreens, a: Activity) {
        val problems = ArrayList<String>()
        fun check(what: String, ok: Boolean) { if (!ok) problems += what }
        for (vod in listOf(true, false)) {
            val kind = if (vod) "movie" else "channel"
            val fake = Fake()
            val ours = r.replace(a, "miniPlayer", fake)
            a.put("currentMiniUrl", r.provider.address + "/movie/none.mkv")
            a.put("currentMiniTitle", "The Long Tide")
            a.put("currentMiniIsVod", vod)
            fun fresh() { a.put("miniRetryCount", 0); a.field<kotlinx.coroutines.Job?>("miniPlayJob")?.cancel(); fake.calls.clear() }
            fresh()
            ours.forEach { it.onPlayerError(error()) }
            pass(4_000)
            check("$kind: not opened again after an error ${fake.calls}", fake.prepared == 1)
            if (vod) check("the movie started over at ${fake.at} ${fake.calls}", fake.at == 600_000L)
            // A live stream that simply ends (the provider closed it) is opened again; a finished movie isn't.
            fresh()
            fake.state = Player.STATE_ENDED
            ours.forEach { it.onPlaybackStateChanged(Player.STATE_ENDED) }
            pass(4_000)
            check("$kind that ended: opened ${fake.prepared} times", fake.prepared == if (vod) 0 else 1)
            // Broken the moment it opens, over and over: it stops trying.
            fresh()
            repeat(20) {
                fake.state = Player.STATE_READY
                ours.forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
                pass(500)
                ours.forEach { it.onPlayerError(error()) }
                pass(4_000)
            }
            check("$kind that breaks as it opens: opened ${fake.prepared} times", fake.prepared in 1..6)
            // Trouble hours apart is always new trouble.
            fresh()
            repeat(8) {
                fake.state = Player.STATE_READY
                ours.forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
                pass(60_000)
                ours.forEach { it.onPlayerError(error()) }
                pass(4_000)
            }
            check("$kind with trouble now and then: opened ${fake.prepared} of 8 times", fake.prepared == 8)
            // A real one back in, for the next round to take its place.
            a.call(if (a is TvHomeActivity) "setupMiniPlayer" else "initMiniPlayer")
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test fun `The phone's small player recovers without losing the place`() = phone().run { smallPlayer(this, up(HomeActivity::class.java).get()) }

    @Test fun `The TV's small player recovers without losing the place`() = tv().run { smallPlayer(this, up(TvHomeActivity::class.java).get()) }

    @Test fun `The TV's small player picks a movie up where it was after another screen`() = tv().run {
        val c = up(TvHomeActivity::class.java)
        val a = c.get()
        settle(20)
        val fake = Fake()
        replace(a, "miniPlayer", fake)
        a.put("currentMiniUrl", provider.address + "/movie/none.mkv")
        a.put("currentMiniIsVod", true)
        a.put("coldBootResumeInProgress", false)
        c.pause().stop()
        // What opening the movie full screen leaves behind: stopped, still holding its place.
        fake.calls.clear()
        fake.state = Player.STATE_IDLE
        c.restart().resume()
        settle(4)
        assertEquals("${fake.calls}", 600_000L, fake.at)
        assertTrue("${fake.calls}", fake.prepared > 0)
    }

    // ── Listeners that pile up ──

    private fun watchers(vm: HomeViewModel) = listOf(vm.mergedCategories, vm.mergedVodCategories, vm.mergedSeriesCategories, vm.mergedVodServers, vm.mergedSeriesServers, vm.mergedChannels, vm.similarChannels)
        .map { (it as MutableStateFlow<*>).subscriptionCount.value }

    private fun CategoryAdapter.pick(c: CategoryEntity) = field<(CategoryEntity) -> Unit>("onCategoryClick")(c)

    @Test fun `Going in and out of a provider leaves nothing behind on the TV`() = tv().run {
        with(PhoneTour) { others() }
        val a = up(TvHomeActivity::class.java).get()
        settle(30)
        val vm = a.call("getViewModel") as HomeViewModel
        val folders = a.field<CategoryAdapter>("categoryAdapter")
        fun choice(type: String, name: String) = TvHomeActivity::class.java.declaredClasses.first { it.simpleName == type }.enumConstants!!.first { "$it" == name }
        a.put("currentSection", choice("Section", "PROVIDERS"))
        fun round() {
            for (mode in listOf("CHANNELS", "MOVIES", "SERIES")) {
                a.put("providersMode", choice("ProvidersMode", mode))
                vm.resetMergedSelection(); vm.resetMergedVodSelection(); vm.resetMergedSeriesSelection()
                settle(2)
                when (mode) { "MOVIES" -> a.call("showMergedVodPanel"); "SERIES" -> a.call("showMergedSeriesPanel") }
                settle(2)
                folders.pick(CategoryEntity("0", "Second", 0, "merged_server"))
                settle(2)
            }
        }
        round()
        val once = watchers(vm)
        repeat(4) { round() }
        assertEquals(once, watchers(vm))
    }

    @Test fun `Going in and out of a provider leaves nothing behind on the phone, and the list stays`() = phone().run {
        with(PhoneTour) { others() }
        val a = up(HomeActivity::class.java).get()
        settle(40)
        val vm = a.call("getViewModel") as HomeViewModel
        a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_PROVIDERS)!!.select()
        settle(30)
        val folders = a.field<CategoryAdapter>("categoryAdapter")
        a.call("showAllProvidersFromTop"); settle(10)
        val providers = folders.currentList.map { it.categoryName }
        assertTrue("$providers", providers.any { "Second" in it })
        fun round() {
            folders.pick(folders.currentList.first { "Second" in it.categoryName }); settle(10)
            assertTrue("its folders", folders.currentList.isNotEmpty())
            folders.pick(folders.currentList.first()); settle(10)
            // Providers again: its folders. Once more: all the providers.
            a.call("stepBackProvidersOneLevel"); settle(10)
            a.call("stepBackProvidersOneLevel"); settle(10)
        }
        round()
        val once = watchers(vm)
        assertEquals("the providers are listed", providers, folders.currentList.map { it.categoryName })
        repeat(4) { round() }
        assertEquals(once, watchers(vm))
        assertEquals("the providers are listed", providers, folders.currentList.map { it.categoryName })
    }

    // ── Recordings ──

    @Test fun `A recording saved as its screen is closed still has its alarm`() = phone().run {
        app.db.openHelper.writableDatabase.execSQL("DELETE FROM recordings")
        val c = up(com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java)
        val channel = runBlocking { app.db.channelDao().getAllChannels().first().first() }
        c.get().call("scheduleRecording", of(ChannelEntity::class.java, channel), of(long, System.currentTimeMillis() + 7_200_000L), of(long, 1_800_000L))
        fun saved() = runBlocking { app.db.recordingDao().getScheduledOrRecording() }
        // One step at a time, so the screen goes at the moment the row is in and nothing else has run.
        var n = 0
        while (saved().isEmpty() && n++ < 4000) step()
        assertEquals("saved (${ShadowToast.getTextOfLatestToast()})", 1, saved().size)
        c.pause().stop().destroy()
        settle(20)
        assertTrue("alarm set", com.iptvapp.service.RecordingAlarms.isArmed(app, saved().single().id))
    }

    // ── The guide ──

    @Test fun `The automatic guide refresh runs when Android won't let it be a foreground service`() = phone().run {
        provider.guide = guideNow()
        var refused = 0
        val worker = guideWorker(automatic = true) { refused++ }
        val done = java.util.concurrent.atomic.AtomicReference<Any?>()
        val t = kotlin.concurrent.thread { done.set(runCatching { runBlocking { worker.doWork() } }.getOrElse { it }) }
        var n = 0
        while (t.isAlive && n++ < 1500) { idle(50); Thread.sleep(10) }
        assertEquals(1, refused)
        assertTrue("${done.get()}", done.get() is androidx.work.ListenableWorker.Result.Success)
        assertEquals("the guide was fetched", 1, provider.guides.get())
        assertEquals("no notification left behind", 0, shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).activeNotifications.count { it.id == 3001 })
    }

    private fun RealScreens.guideWorker(automatic: Boolean, refused: () -> Unit = {}) = androidx.work.testing.TestListenableWorkerBuilder.from(app, com.iptvapp.worker.EpgRefreshWorker::class.java)
        .setInputData(androidx.work.workDataOf(com.iptvapp.worker.EpgRefreshWorker.KEY_USE_SAVED_SETTING to automatic))
        .setForegroundUpdater { _, _, _ ->
            refused()
            com.google.common.util.concurrent.Futures.immediateFailedFuture(android.app.ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false"))
        }
        .setWorkerFactory(object : androidx.work.WorkerFactory() {
            override fun createWorker(appContext: android.content.Context, workerClassName: String, workerParameters: androidx.work.WorkerParameters) =
                com.iptvapp.worker.EpgRefreshWorker(appContext, workerParameters, app.launcherRepository, app.db, app.prefs)
        }).build() as com.iptvapp.worker.EpgRefreshWorker

    @Test fun `The automatic refresh waits for one started by hand, and does the work if that one doesn't`() = phone().run {
        provider.guide = guideNow()
        for (stopped in listOf(false, true)) {
            provider.guides.set(0)
            val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
            fun until(what: String, ok: () -> Boolean) { var n = 0; while (!ok() && n++ < 2000) { idle(20); Thread.sleep(5) }; assertTrue(what, ok()) }
            val byHand = scope.async { guideWorker(automatic = false).doWork() }
            until("it is downloading") { provider.guides.get() == 1 }
            val automatic = scope.async { guideWorker(automatic = true).doWork() }
            repeat(5) { idle(20); Thread.sleep(10) }
            assertFalse("it waits", automatic.isCompleted)
            if (stopped) byHand.cancel()
            until("it is done") { automatic.isCompleted }
            assertTrue(runBlocking { automatic.await() } is androidx.work.ListenableWorker.Result.Success)
            assertEquals(if (stopped) "it did the work itself" else "nothing to add", if (stopped) 2 else 1, provider.guides.get())
        }
    }

    private fun guideNow(): String {
        val now = System.currentTimeMillis()
        val f = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
        return """<?xml version="1.0"?><tv><channel id="epg0"><display-name>City News 24</display-name></channel>""" +
            """<programme channel="epg0" start="${f.format(java.util.Date(now))}" stop="${f.format(java.util.Date(now + 3_600_000L))}"><title>Nightly</title></programme></tv>"""
    }

    @Test fun `Guide refreshes that overlap are one download`() = phone().run {
        provider.guide = guideNow()
        val wrote = runBlocking(Dispatchers.IO) { listOf(1, 2, 3).map { async { app.launcherRepository.fetchXmltvEpg() } }.map { it.await() } }
        assertEquals("downloads", 1, provider.guides.get())
        assertEquals("each one's answer", listOf(1, 1, 1), wrote)
        // Later is a new refresh.
        runBlocking { app.launcherRepository.fetchXmltvEpg() }
        assertEquals(2, provider.guides.get())
    }
}
