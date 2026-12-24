package com.iptvapp.ui.cinematic

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.IptvApplication
import com.iptvapp.data.local.PrefsSnapshot
import com.iptvapp.data.local.dataStore
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * MKTV's own screens, opened for real on made-up data (SampleProvider, on this computer), in
 * either interface. For pictures side by side and for checking the remote on them.
 */
class RealScreens(private val screens: ScreenRule, private val mode: InterfaceMode, touch: Boolean = false) {
    val provider = SampleProvider()
    val app: IptvApplication = ApplicationProvider.getApplicationContext()
    val out = File(System.getProperty("user.dir"), "build/cine-shots").apply { mkdirs() }

    init {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(touch)
        if (com.google.firebase.FirebaseApp.getApps(app).isEmpty()) {
            com.google.firebase.FirebaseApp.initializeApp(app, com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId("1:1:android:1").setProjectId("screens-test").setApiKey("test").build())
        }
        // Home asks GitHub for the newest version, for real. Once that is this one, "What's new" would open over it.
        app.getSharedPreferences("update_prefs", android.content.Context.MODE_PRIVATE).edit().putLong("last_seen_version_code", Long.MAX_VALUE).commit()
        runBlocking {
            app.dataStore.edit { it.clear() }
            app.prefs.saveCredentials(provider.address, "someone", "nothing")
            app.prefs.setInterfaceMode(mode)
            com.iptvapp.ui.onboarding.FeatureTourDialog.markSeen(app)
            kotlinx.coroutines.withTimeout(5_000) { PrefsSnapshot.awaitForTest { it.asMap().any { (k, v) -> k.name == "interface_mode" && v == mode.id } } }
        }
        seed()
    }

    /** Leaves the next test in this process nothing of ours. */
    fun close() {
        provider.stop()
        // Not on this thread: a screen's own last setting may be waiting for it to be saved first.
        val clear = java.util.concurrent.FutureTask {
            runBlocking {
                app.dataStore.edit { it.clear() }
                kotlinx.coroutines.withTimeout(5_000) { PrefsSnapshot.awaitForTest { it.asMap().isEmpty() } }
            }
        }
        kotlin.concurrent.thread(isDaemon = true) { clear.run() }
        while (!clear.isDone) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(1) }
        clear.get()
    }

    private fun seed() = runBlocking {
        val now = System.currentTimeMillis()
        val db = app.db
        db.categoryDao().upsertCategories(listOf("News", "Sports", "Entertainment", "Movies", "Kids").mapIndexed { i, n -> CategoryEntity("${i + 1}", "US| $n", 0, "live") } +
            listOf("US| Drama", "US| Comedy", "US| Action").mapIndexed { i, n -> CategoryEntity("v${i + 1}", n, 0, "vod") } +
            listOf("Series").mapIndexed { i, n -> CategoryEntity("s${i + 1}", n, 0, "series") })
        val names = listOf("City News 24", "Sports One", "Discovery North", "Kitchen TV", "Movie Classics", "Kids Club", "World Report", "Arena HD", "Cinema Gold", "Weather Now", "Music Box", "Travel Air")
        db.channelDao().upsertChannels(names.mapIndexed { i, n ->
            ChannelEntity(100 + i, n, if (i % 4 == 3) null else provider.logo(n), "${i % 5 + 1}", "epg$i", if (i % 3 == 0) 1 else 0, 3, i + 1, isFavorite = i < 5, favOrder = i, lastWatched = now - i * 60_000L)
        })
        val shows = listOf("Morning Report", "Cup Night: Semifinal", "Rivers of Ice", "Sunday Table", "Harbor Lights", "Paper Moons", "The Long Tide", "Copper Canyon", "Field Notes")
        val half = 30 * 60_000L
        val from = now / half * half - 4 * half
        db.epgDao().upsertEpg(names.indices.flatMap { c ->
            var at = from
            (0 until 14).map { p ->
                val len = half * (1 + (c + p) % 3)
                val start = at
                at += len
                EpgEntity(-1, "e$c-$p", 100 + c, shows[(c * 2 + p) % shows.size], "What happens next surprises everyone in town, and nobody more than the people who thought they knew it best.",
                    start / 1000, at / 1000, if (now in start until at) 1 else 0, if (c % 3 == 0) 1 else 0)
            }
        })
        val films = listOf("The Long Tide", "Night Signal", "Paper Moons", "Copper Canyon", "Low Orbit", "The Quiet Mile", "Saltwater", "Second Winter", "Glass Harbor", "North by Rail", "Ember Row", "Two Rivers")
        db.vodDao().upsertVod(films.mapIndexed { i, n ->
            VodEntity(500 + i, n, if (i == 5) null else provider.picture("movie$i"), "v${i % 3 + 1}", "${6 + i % 4}.${i % 10}", "mkv", "${now / 1000 - i * 86_400}",
                watchedMs = if (i < 2) 50 * 60_000L else 0, durationMs = if (i < 2) 110 * 60_000L else 0, lastWatchedAt = if (i < 2) now - i * 3_600_000L else 0)
        })
        db.seriesDao().upsertSeries(listOf("Harbor Lights", "Field Notes", "Glasshouse", "Station Nine", "Old Town").mapIndexed { i, n ->
            SeriesEntity(700 + i, n, provider.picture("series$i"), "Four neighbors keep one secret between them.", listOf("Drama", "Comedy", "Drama, Mystery", "Action", "Documentary")[i], "8.${i}", "s1")
        })
        db.episodeWatchedDao().upsert(com.iptvapp.data.local.entities.EpisodeWatchedEntity(700, 2, 4, 0L, 26 * 60_000L, 44 * 60_000L))
        if (db.recordingDao().getAll().first().isEmpty()) {
            db.recordingDao().insert(RecordingEntity(streamId = 101, channelName = "Sports One", scheduledStartMs = now - 86_400_000L, durationMs = 7_200_000L, outputPath = "/none/a.ts", status = "DONE", programTitle = "The Long Tide"))
            db.recordingDao().insert(RecordingEntity(streamId = 102, channelName = "Discovery North", scheduledStartMs = now + 7_200_000L, durationMs = 3_600_000L, outputPath = "/none/b.ts", status = "SCHEDULED", programTitle = "Harbor Lights"))
            db.recordingDao().insert(RecordingEntity(streamId = 100, channelName = "City News 24", scheduledStartMs = now - 1_500_000L, durationMs = 3_600_000L, outputPath = "/none/c.ts", status = "RECORDING"))
            db.recordingDao().insert(RecordingEntity(streamId = 103, channelName = "Kitchen TV", scheduledStartMs = now - 90_000_000L, durationMs = 1_800_000L, outputPath = "/none/d.ts", status = "FAILED", failureReason = "Your provider allows one stream at a time", programTitle = "Sunday Table"))
        }
    }

    fun <T : Activity> open(type: Class<T>, intent: Intent = Intent(app, type)): T =
        screens.track(Robolectric.buildActivity(type, intent)).setup().visible().get().also { a ->
            // Robolectric answers Activity.getCurrentFocus itself, and has to be told.
            a.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> org.robolectric.Shadows.shadowOf(a).setCurrentFocus(now) }
            org.robolectric.Shadows.shadowOf(a).setCurrentFocus(a.window.decorView.findFocus())
            settle()
        }

    fun settle(times: Int = 20) = repeat(times) { ShadowLooper.idleMainLooper(150, TimeUnit.MILLISECONDS); Thread.sleep(15) }

    /** One press, with what the window does itself when no view took an arrow. */
    fun press(a: Activity, code: Int, times: Int = 1) = repeat(times) {
        val took = a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        val direction = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> android.view.View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> android.view.View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> android.view.View.FOCUS_DOWN
            else -> 0
        }
        if (!took && direction != 0) a.currentFocus?.focusSearch(direction)?.requestFocus(direction)
        settle(4)
    }

    /** The dialog on top, as it is drawn (it has a window of its own). */
    fun shootDialog(name: String) {
        settle(10)
        draw(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, name)
    }

    fun shoot(a: Activity, name: String) {
        settle(10)
        val root = a.window.decorView
        draw(root, name)
        println("$name ${mode.id}: on ${describe(a)} | decor ${root.findFocus()} touch ${root.isInTouchMode} window ${root.hasWindowFocus()} resumed ${(a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState} finishing ${a.isFinishing}")
    }

    private fun draw(root: android.view.View, name: String) {
        val bmp = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(out, "$name-${mode.id}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** High-Visibility: extra large text, bold focus. */
    fun largeText() = runBlocking {
        app.prefs.setAccessibility(com.iptvapp.data.accessibility.AccessibilitySettings.SENIOR)
        kotlinx.coroutines.withTimeout(5_000) { while (!app.prefs.accessibilityNow().seniorMode) kotlinx.coroutines.delay(20) }
    }

    fun describe(a: Activity): String = a.currentFocus?.let { v ->
        val id = runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault("-")
        "$id ${(v.contentDescription ?: (v as? android.widget.TextView)?.text ?: "")}".trim()
    } ?: "nothing"
}
