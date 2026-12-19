package com.iptvapp.screensaver

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import java.lang.ref.WeakReference

/**
 * Starts the Interactive Screensaver by itself when the person has turned that on and MKTV has sat
 * untouched long enough ([IdleRules]). Every MKTV screen (MktvActivity) reports keys, touches and
 * when it's in front; nothing runs while MKTV is in the background. The screensaver opens on top
 * of the screen that was showing, so closing it brings that screen straight back.
 */
object ScreensaverGate {

    /** A screen the screensaver never starts over: playback, logins, Family Support, itself. */
    interface Never

    /** A screen that sometimes can't have it (TV Home while its mini player plays). */
    interface Guard {
        fun allowsScreensaver(): Boolean
    }

    private val handler = Handler(Looper.getMainLooper())
    private var front: WeakReference<Activity>? = null
    @Volatile private var lastInputMs = SystemClock.elapsedRealtime()
    private var settingsSource: (Context) -> ScreensaverSettings = { ctx ->
        com.iptvapp.handoff.Handoff.deps(ctx).preferences().screensaverSettingsNow()
    }
    private val check = Runnable { checkNow() }

    /** Any key, touch or remote press on an MKTV screen. */
    fun onInput() {
        lastInputMs = SystemClock.elapsedRealtime()
    }

    fun onResumed(activity: Activity) {
        front = WeakReference(activity)
        onInput()
        schedule(1_000L)
    }

    fun onPaused(activity: Activity) {
        if (front?.get() === activity) {
            front = null
            handler.removeCallbacks(check)
        }
    }

    /** Settings changed (turned on, new wait): count from now. */
    fun settingsChanged() {
        onInput()
        schedule(1_000L)
    }

    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(check)
        if (front?.get() != null) handler.postDelayed(check, delayMs)
    }

    fun facts(activity: Activity?, nowMs: Long = SystemClock.elapsedRealtime()): IdleFacts {
        val a = activity?.takeUnless { it.isFinishing || it.isDestroyed }
        return IdleFacts(
            nowMs = nowMs,
            lastInputMs = lastInputMs,
            inFront = a != null,
            screenAllows = a != null && a !is Never && (a as? Guard)?.allowsScreensaver() != false,
            playing = a != null && (isPlaying(a) || videoShowing(a.window?.decorView)),
            support = com.iptvapp.support.FamilySupport.busy,
            windowFocused = a?.hasWindowFocus() == true,
            car = a != null && isCar(a),
        )
    }

    private fun checkNow() {
        val a = front?.get() ?: return
        val settings = try { settingsSource(a) } catch (_: Exception) { return }
        if (!settings.enabled) return
        val f = facts(a)
        if (IdleRules.shouldStart(settings, f)) {
            onInput()
            ScreensaverLauncher.start(a, automatic = true)
            return
        }
        schedule(IdleRules.nextCheckMs(settings, f))
    }

    private fun isPlaying(context: Context): Boolean = try {
        (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
    } catch (_: Exception) { false }

    /**
     * True when a video on this screen is playing or about to (buffering with play pressed): Home's
     * and Sports' mini players and the tile previews, which may be muted so the audio check misses
     * them.
     */
    fun videoShowing(root: android.view.View?): Boolean {
        if (root == null || !root.isShown) return false
        if (root is androidx.media3.ui.PlayerView) {
            val p = root.player ?: return false
            return p.isPlaying || (p.playWhenReady && p.playbackState == androidx.media3.common.Player.STATE_BUFFERING)
        }
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) if (videoShowing(root.getChildAt(i))) return true
        return false
    }

    fun isCar(context: Context): Boolean = try {
        (context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_CAR
    } catch (_: Exception) { false }

    @VisibleForTesting
    internal fun useSettingsForTest(source: ((Context) -> ScreensaverSettings)?) {
        settingsSource = source ?: { ctx -> com.iptvapp.handoff.Handoff.deps(ctx).preferences().screensaverSettingsNow() }
    }

    @VisibleForTesting
    internal fun setLastInputForTest(ms: Long) { lastInputMs = ms }

    @VisibleForTesting
    internal fun runCheckForTest() = checkNow()
}

/** Opens the screensaver over [from]; closing it returns to [from]. */
object ScreensaverLauncher {
    const val EXTRA_AUTOMATIC = "automatic"
    const val EXTRA_PREVIEW_MODE = "preview_mode"

    fun start(from: Context, automatic: Boolean = false, previewMode: ScreensaverMode? = null) {
        val i = Intent(from, com.iptvapp.ui.screensaver.ScreensaverActivity::class.java)
            .putExtra(EXTRA_AUTOMATIC, automatic)
        previewMode?.let { i.putExtra(EXTRA_PREVIEW_MODE, it.id) }
        if (from !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        from.startActivity(i)
    }
}
