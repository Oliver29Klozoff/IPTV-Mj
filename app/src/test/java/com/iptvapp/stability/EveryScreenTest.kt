package com.iptvapp.stability

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Parcel
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.TimeUnit

/**
 * Every screen MKTV has, through what Android does to a screen: attached before it has a context
 * of its own, opened, put away and brought back, killed and rebuilt from its saved state, turned,
 * and closed while it is still loading. Nothing may end in a crash, on any kind of device, in
 * either interface.
 *
 * SCREENS_ALL=1 runs every interface on every shape, and more moments; otherwise each shape gets one interface.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-420dpi")
class EveryScreenTest {
    @get:Rule val screens = ScreenRule()
    private var real: RealScreens? = null
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @After fun clean() {
        real?.close()
        Thread.setDefaultUncaughtExceptionHandler(before)
        PhoneTour.become("phone")
    }

    private fun shape(name: String) {
        if (name != "tv") return PhoneTour.become(name)
        PhoneTour.turn(android.view.Surface.ROTATION_0)
        RuntimeEnvironment.setQualifiers("w960dp-h540dp-land-television-xhdpi-notouch-dpad")
    }

    /** Every MKTV activity in the manifest: a new screen is covered without anyone remembering to add it. */
    @Suppress("UNCHECKED_CAST")
    private fun RealScreens.all(): List<Class<out Activity>> =
        app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_ACTIVITIES).activities!!
            .map { it.name }.filter { it.startsWith("com.iptvapp.") }.distinct().map { Class.forName(it) as Class<out Activity> }

    private fun RealScreens.intents(type: Class<out Activity>): List<Intent> {
        fun i() = Intent(app, type)
        return when (type.simpleName) {
            "PlayerActivity" -> listOf(
                i().putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102),
                i().putExtra("stream_url", provider.address + "/movie/none.mkv").putExtra("stream_title", "The Long Tide").putExtra("stream_id", 500).putExtra("is_vod", true).putExtra("resume_ms", 600_000L),
            )
            "VodDetailActivity" -> listOf(i().putExtra("vod_stream_id", 500).putExtra("vod_name", "The Long Tide").putExtra("vod_cover", provider.picture("movie0")))
            "MergedVodDetailActivity" -> listOf(i().putExtra("server_index", 0).putExtra("vod_stream_id", 900).putExtra("vod_name", "Night Signal"))
            "SeriesDetailActivity" -> listOf(i().putExtra("series_id", 700).putExtra("series_name", "Harbor Lights").putExtra("series_cover", provider.picture("series0")))
            "EpgFixChannelActivity" -> listOf(i().putExtra("stream_id", 103).putExtra("name", "Kitchen TV").putExtra("epg_id", "epg3").putExtra("provider", "Primary"))
            "HomeCollectionActivity" -> listOf(i().putExtra(com.iptvapp.ui.home.HomeCollectionActivity.EXTRA_SECTION, com.iptvapp.data.home.HomeLayout.Builtin.TOP_FAVORITES.id))
            "MosaicActivity" -> listOf(i(), i().putExtra(com.iptvapp.ui.mosaic.MosaicActivity.EXTRA_STANDARD_LAYOUT, true))
            "SearchActivity" -> listOf(i().putExtra(com.iptvapp.ui.search.SearchActivity.EXTRA_QUERY, "long"))
            else -> listOf(i())
        }
    }

    /** As Android does it: the screen's base context already points at the screen, which has none yet. */
    private fun RealScreens.attach(type: Class<out Activity>) {
        val a = type.getDeclaredConstructor().newInstance()
        val base = app.createConfigurationContext(Configuration())
        ReflectionHelpers.callInstanceMethod<Unit>(base, "setOuterContext", ClassParameter.from(Context::class.java, a))
        ReflectionHelpers.callInstanceMethod<Unit>(a, "attachBaseContext", ClassParameter.from(Context::class.java, base))
        checkNotNull(a.resources)
    }

    /** What is left of a screen's state once Android has killed the app: only what survives being written out. */
    private fun revived(b: Bundle): Bundle {
        val p = Parcel.obtain()
        try {
            p.writeBundle(b)
            p.setDataPosition(0)
            return p.readBundle(javaClass.classLoader)!!
        } finally { p.recycle() }
    }

    private fun RealScreens.quick() = settle(4)

    private fun RealScreens.live(type: Class<out Activity>, intent: Intent, step: (String) -> Unit) {
        step("open")
        val first = screens.track(Robolectric.buildActivity(type, Intent(intent)))
        first.create()
        // Only passes something on and is gone, as Android then leaves it.
        if (first.get().isFinishing) { first.destroy(); quick(); return }
        first.start().postCreate(null).resume().visible(); quick()
        step("another app and back")
        if (!first.get().isFinishing) { first.pause().stop(); quick(); first.restart().resume(); quick() }
        step("killed")
        val saved = Bundle()
        first.pause()
        first.saveInstanceState(saved)
        first.stop().destroy(); quick()
        step("rebuilt from its saved state")
        val kept = revived(saved)
        val second = screens.track(Robolectric.buildActivity(type, Intent(intent)))
        second.create(kept).start().restoreInstanceState(kept).postCreate(kept).resume().visible(); quick()
        step("closed")
        second.pause().stop().destroy(); quick()
        // At several moments of its loading: before anything arrived, and with things half shown.
        for (moment in if (System.getenv("SCREENS_ALL") == "1") listOf(0, 1, 2, 4, 7) else listOf(0, 3)) {
            step("closed while loading ($moment)")
            val c = screens.track(Robolectric.buildActivity(type, Intent(intent)))
            c.create().start().postCreate(null).resume().visible()
            repeat(moment) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(4) }
            c.pause().stop().destroy(); quick()
        }
    }

    private fun tour(shape: String, mode: InterfaceMode) {
        shape(shape)
        val r = RealScreens(screens, mode, touch = shape != "tv").also { real = it }
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(r.app)
        // The person has another provider too.
        with(PhoneTour) { r.others() }
        // The same failure is said once, with everywhere it happened.
        val failures = java.util.Collections.synchronizedMap(LinkedHashMap<String, MutableList<String>>())
        var at = ""
        fun fail(e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            // Google's own services, which a test has none of.
            if (root.stackTrace.any { "firebase.sessions" in it.className } || root.message.orEmpty().startsWith("MlKitContext")) return
            val where = root.stackTrace.filter { "com.iptvapp" in it.className && "EveryScreenTest" !in it.className }
            failures.getOrPut("$root\n" + (where.ifEmpty { root.stackTrace.toList() }).take(8).joinToString("\n") { "      $it" }) { ArrayList() } += at
        }
        // Background work that fails with nobody to catch it ends the app on a real device.
        Thread.setDefaultUncaughtExceptionHandler { _, e -> fail(e) }
        val only = System.getenv("SCREENS_ONLY")?.let(::Regex)
        for (type in r.all().filter { only == null || only.containsMatchIn(it.simpleName) }) {
            at = "$shape ${mode.id} ${type.simpleName} attached"
            try { r.attach(type) } catch (e: Throwable) { fail(e) }
            for (intent in r.intents(type)) {
                try { r.live(type, intent) { at = "$shape ${mode.id} ${type.simpleName} $it" } } catch (e: Throwable) { fail(e) }
            }
            org.robolectric.shadows.ShadowDialog.reset()
        }
        assertEquals("", failures.entries.joinToString("\n\n") { (what, places) -> "${places.distinct()}\n$what" })
    }

    private fun both(shape: String, usual: InterfaceMode) {
        if (System.getenv("SCREENS_ALL") == "1") for (m in InterfaceMode.entries) { tour(shape, m); real?.close(); real = null; screens.closeAll() }
        else tour(shape, usual)
    }

    @Test fun phone() = both("phone", InterfaceMode.CINEMATIC)
    @Test fun phoneOnItsSide() = both("side", InterfaceMode.CLASSIC)
    @Test fun carBox() = both("car", InterfaceMode.CINEMATIC)
    @Test fun tv() = both("tv", InterfaceMode.CINEMATIC)
}
