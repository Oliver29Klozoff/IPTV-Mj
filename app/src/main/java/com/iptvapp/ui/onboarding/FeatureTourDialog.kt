package com.iptvapp.ui.onboarding

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import kotlinx.coroutines.launch
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.util.isLargeScreenDevice

/**
 * Entry point for the app's onboarding tour — kept as the same object/API the rest of the app
 * already calls (showIfNeeded from HomeActivity/TvHomeActivity), but now drives
 * SpotlightTourController against the real running UI instead of showing a static AlertDialog
 * carousel disconnected from the actual screen. Steps are platform-specific (phone tabs vs TV
 * sidebar buttons are completely different views), built by buildPhoneSteps/buildTvSteps below.
 */
object FeatureTourDialog {

    // Bump this whenever the tour content changes meaningfully — showIfNeeded() compares
    // against a stored version number (not just a shown/not-shown flag), so existing users
    // who already dismissed an older tour see the refreshed one once too, instead of it
    // silently staying stuck on whatever was current when they first installed.
    private const val TOUR_VERSION = 3

    const val EXTRA_START_TOUR = "start_feature_tour"

    /** The tour points at real Home-screen tabs/buttons, so it can't run in place over
     * Settings (or any other screen) — this finishes the calling activity and relaunches
     * Home with a flag telling it to start the tour immediately once it's back on screen. */
    fun startFromSettings(activity: AppCompatActivity) {
        val homeClass = if (activity.isLargeScreenDevice())
            TvHomeActivity::class.java else HomeActivity::class.java
        activity.startActivity(Intent(activity, homeClass).apply {
            putExtra(EXTRA_START_TOUR, true)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        activity.finish()
    }

    /**
     * First-time setup offers the tour as a button ("Take a quick tour") instead of springing it
     * on Home, so it's marked as seen here; Settings and that button still start it.
     */
    fun markSeen(context: Context) {
        context.getSharedPreferences("tour_prefs", Context.MODE_PRIVATE)
            .edit().putInt("tour_shown_version", TOUR_VERSION).apply()
    }

    /**
     * Home's part, from onCreate (with its [savedInstanceState]) and onNewIntent: a tour asked for
     * (Settings, first-time setup) is taken off the intent once, so a rotation or a later return to
     * Home never starts it again, and opens once Home is on screen. Settings always replays it,
     * whether or not it was seen. Without a request: the first-run tour, as before.
     */
    fun handleLaunch(activity: AppCompatActivity, intent: Intent?, savedInstanceState: Bundle?) {
        val asked = intent?.getBooleanExtra(EXTRA_START_TOUR, false) == true
        if (asked) intent?.removeExtra(EXTRA_START_TOUR)
        // Recreated (rotation, theme): the screen before it already handled the request.
        if (savedInstanceState != null) return
        if (!asked) { showIfNeeded(activity); return }
        activity.lifecycleScope.launch {
            // Home is resumed and has had its first layout pass before the tour looks for buttons.
            activity.lifecycle.withResumed {}
            activity.window.decorView.post {
                if (!activity.isFinishing && !activity.isDestroyed) chooseTopic(activity)
            }
        }
    }

    /** Topics of the tour: Home's buttons, or one feature at a time. */
    enum class Topic(val label: String) {
        HOME("Home basics (the full tour)"),
        WHATS_NEW("Newer features, one after another"),
        SMART_CHANNELS("Smart Channels"),
        CONCIERGE("Concierge (ask in your own words)"),
        FAMILY_SUPPORT("Family Support"),
        DEVICE_CENTER("Device Center"),
        FIX_MY_MKTV("Fix My MKTV"),
        SCREENSAVER("Interactive Screensaver"),
        EASY_TRANSFER("Easy Transfer & Setup Profiles"),
    }

    /** At most one topic list at a time on a screen (two quick taps on Feature Tour). */
    private var chooser: java.lang.ref.WeakReference<androidx.appcompat.app.AlertDialog>? = null
    private var chooserOwner: java.lang.ref.WeakReference<android.app.Activity>? = null

    /** The topic list; the full Home tour first. */
    fun chooseTopic(activity: AppCompatActivity) {
        val open = chooser?.get()?.takeIf { it.isShowing && chooserOwner?.get() === activity }
        if (SpotlightTourController.isShowing(activity) || open != null) return
        val topics = Topic.entries
        val dialog = androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("Feature Tour")
            .setItems(topics.map { it.label }.toTypedArray()) { _, which -> show(activity, topics[which]) }
            .setNegativeButton("Close", null)
            .show()
        chooser = java.lang.ref.WeakReference(dialog)
        chooserOwner = java.lang.ref.WeakReference(activity)
    }

    fun showIfNeeded(activity: AppCompatActivity) {
        val prefs = activity.getSharedPreferences("tour_prefs", Context.MODE_PRIVATE)
        if (prefs.getInt("tour_shown_version", 0) >= TOUR_VERSION) return
        show(activity) {
            prefs.edit().putInt("tour_shown_version", TOUR_VERSION).apply()
        }
    }

    fun show(activity: AppCompatActivity, onDone: (() -> Unit)? = null) = show(activity, Topic.HOME, onDone)

    fun show(activity: AppCompatActivity, topic: Topic, onDone: (() -> Unit)? = null) {
        val tv = activity is TvHomeActivity
        val home = when (activity) {
            is TvHomeActivity -> buildTvSteps()
            is HomeActivity -> buildPhoneSteps()
            else -> return
        }
        val steps = when (topic) {
            Topic.HOME -> home
            Topic.WHATS_NEW -> featureSteps(tv)
            else -> listOfNotNull(featureStep(topic, tv))
        }
        SpotlightTourController.start(activity, steps, onDone)
    }

    /** The newer features, each a short card (they live in Settings and menus, not on Home). */
    fun featureSteps(tv: Boolean): List<SpotlightStep> =
        Topic.entries.filter { it != Topic.HOME && it != Topic.WHATS_NEW }.mapNotNull { featureStep(it, tv) }

    internal fun featureStep(topic: Topic, tv: Boolean): SpotlightStep? {
        val settings = if (tv) "Settings in the sidebar" else "Settings"
        return when (topic) {
            Topic.SMART_CHANNELS -> SpotlightStep("🔗", "Smart Channels",
                "A channel you have more than once (HD, SD, backup feeds) can become one Smart Channel that switches to a working feed by itself. Set it up in $settings → Channels & Guide, under Duplicate channels & backup streams.")
            Topic.CONCIERGE -> SpotlightStep("✦", "Concierge",
                if (tv) "Choose Concierge in the sidebar and say or type what you'd like, such as \"comedy movies from the 90s\" or \"remind me when my team plays\"."
                else "Tap the blue chat button and type what you'd like, such as \"comedy movies from the 90s\" or \"remind me when my team plays\".")
            Topic.FAMILY_SUPPORT -> SpotlightStep("🤝", "Family Support",
                "Get help from someone you trust, or help them. They see only what you allow, and Remote Control is on only while you say so. Find it in $settings → Devices & Family.")
            Topic.DEVICE_CENTER -> SpotlightStep("🖥", "Device Center",
                "See your trusted MKTV devices in one place, and share their health with a helper only if you choose. In $settings, search for \"Device Center\".")
            Topic.FIX_MY_MKTV -> SpotlightStep("🩺", "Fix My MKTV",
                "Something not working? Fix My MKTV checks the app and your provider and offers safe repairs. Find it in $settings → Help & Diagnostics.")
            Topic.SCREENSAVER -> SpotlightStep("🌙", "Interactive Screensaver",
                "When MKTV sits idle it can show the time, weather, artwork or live TV. Pick what it shows in $settings → Personalization, under Interactive Screensaver.")
            Topic.EASY_TRANSFER -> SpotlightStep("📦", "Easy Transfer",
                "Copy your setup to a new device, or give someone a ready-made Setup Profile. Your TV provider login is never copied, and every import can be undone. In $settings → Devices & Family, or search for \"Easy Transfer\".")
            Topic.HOME, Topic.WHATS_NEW -> null
        }
    }

    private fun buildPhoneSteps(): List<SpotlightStep> = listOf(
        SpotlightStep(
            "⭐", "Favorites",
            "Long-press any channel to favorite it, or check its recent reliability (e.g. \"7/10 succeeded recently\") right from that same menu.",
            resolveTarget = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_FAVORITES)?.view },
            onBeforeShow = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_FAVORITES)?.select() }
        ),
        SpotlightStep(
            "▶", "Movies",
            "Browse movies here — tap the sort button in the top bar to reorder by rating, year, or recently added, and titles you've started watching automatically float to the top.",
            resolveTarget = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_MOVIES)?.view },
            onBeforeShow = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_MOVIES)?.select() }
        ),
        SpotlightStep(
            "↕", "Sort Movies & Series",
            "Tap here to reorder the current tab by rating, year, or recently added.",
            resolveTarget = { a ->
                (a as? HomeActivity)?.binding?.btnVodSort?.takeIf { it.visibility == android.view.View.VISIBLE }
            },
            onBeforeShow = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_MOVIES)?.select() },
            skipWhenMissing = true,
        ),
        SpotlightStep(
            "📅", "Guide",
            "Shows what's on now and next per channel. Long-press \"What's On\" for a single feed of what's coming up across all your favorites at once.",
            resolveTarget = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_GUIDE)?.view },
            onBeforeShow = { a -> (a as? HomeActivity)?.binding?.tabLayout?.getTabAt(HomeActivity.TAB_GUIDE)?.select() }
        ),
        SpotlightStep(
            "▶", "Mini Player",
            "Keep browsing while a stream plays here — tap it to go fullscreen, and resuming picks up right where you left off.",
            resolveTarget = { a ->
                (a as? HomeActivity)?.binding?.miniPlayerContainer?.takeIf { it.visibility == android.view.View.VISIBLE }
            },
            // Nothing playing: the card says what it is without pointing at an empty space.
        )
    )

    private fun buildTvSteps(): List<SpotlightStep> = listOf(
        SpotlightStep(
            "⭐", "Favorites",
            "Long-press OK on any channel to favorite it, or check its recent reliability right from that same menu.",
            resolveTarget = { a -> (a as? TvHomeActivity)?.binding?.btnTvFavorites }
        ),
        SpotlightStep(
            "🎬", "Movies",
            "Browse movies here — titles you've started watching automatically float to the top of the list.",
            resolveTarget = { a -> (a as? TvHomeActivity)?.binding?.btnTvMovies }
        ),
        SpotlightStep(
            "📺", "Series",
            "Browse series and resume any episode right where you left off, even across devices if you use Sync.",
            resolveTarget = { a -> (a as? TvHomeActivity)?.binding?.btnTvSeries }
        ),
        SpotlightStep(
            "📅", "Guide",
            "Shows what's on now and next per channel, with day-paging and search.",
            resolveTarget = { a -> (a as? TvHomeActivity)?.binding?.btnTvGuide }
        ),
        SpotlightStep(
            "⚙", "Settings",
            "Use \"🔎 Find in Settings\" here to jump straight to any setting instead of hunting through sections.",
            resolveTarget = { a -> (a as? TvHomeActivity)?.binding?.btnTvSettings }
        )
    )
}
