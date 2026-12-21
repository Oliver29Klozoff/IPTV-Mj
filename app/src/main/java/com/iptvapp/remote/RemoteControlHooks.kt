package com.iptvapp.remote

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * The TV's side of the phone remote, for every MKTV screen at once: whichever one is in front
 * takes the phone's button presses and asks about pairing — Settings, recordings and movie
 * pages included, not only the home screen and the player.
 */
object RemoteControlHooks {

    /** A screen that can put a channel on. Returns false when it can't right now (the player
     * showing a movie, say), and the TV home screen is brought back to do it instead. */
    interface Tuner {
        /** [exact] is the channel itself when the phone's provider is on this TV too; otherwise find [name]. */
        suspend fun remoteTune(name: String, exact: com.iptvapp.util.VoiceTuner.Target? = null): Boolean
    }

    private var installed = false
    @Volatile private var front: WeakReference<Activity>? = null
    private var dialog: AlertDialog? = null
    private var expiryJob: Job? = null
    private val scope = MainScope()

    /** True while an MKTV screen is in front on the TV, so the phone can be told when it isn't. */
    val isInFront: Boolean get() = front?.get() != null

    fun showToast(message: String) {
        front?.get()?.let { activity ->
            activity.runOnUiThread {
                android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Main thread, once (RemoteControlServer.start). */
    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                front = WeakReference(activity)
                showPairingNumber(RemoteControlServer.pairingNumber.value)
            }
            override fun onActivityPaused(activity: Activity) {
                if (front?.get() === activity) {
                    front = null
                    dismissDialog()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        scope.launch {
            RemoteControlServer.commands.collect { command ->
                when (command) {
                    // Not while the pairing question is up: only the TV's own remote may answer it,
                    // so an already paired phone can't let another one in.
                    is RemoteControlServer.Command.Key -> if (dialog == null) front?.get()?.let { pressKey(it, command.keyCode) }
                    is RemoteControlServer.Command.Tune -> tune(app, command)
                    is RemoteControlServer.Command.Home -> if (dialog == null) front?.get()?.let { activity ->
                        if (com.iptvapp.data.easy.EasyMode.isOn(activity)) {
                            // Easy Mode's home is the home screen while it's on.
                            if (activity !is com.iptvapp.ui.easy.EasyHomeActivity) activity.startActivity(
                                Intent(activity, com.iptvapp.ui.easy.EasyHomeActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            )
                        } else if (activity is com.iptvapp.ui.home.TvHomeActivity) {
                            // Movies / Series browsing are views inside this screen, not screens of their own.
                            activity.remoteHome()
                        } else if (activity is com.iptvapp.ui.home.HomeActivity) {
                            // A paired car box with the phone layout: already home.
                        } else if (!activity.isLargeScreenDevice()) {
                            activity.startActivity(
                                Intent(activity, com.iptvapp.ui.home.HomeActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            )
                        } else {
                            activity.startActivity(
                                Intent(activity, com.iptvapp.ui.home.TvHomeActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    .putExtra(com.iptvapp.ui.home.TvHomeActivity.EXTRA_REMOTE_HOME, true)
                            )
                        }
                    }
                    is RemoteControlServer.Command.Fullscreen -> if (dialog == null) front?.get()?.let { activity ->
                        when (activity) {
                            is com.iptvapp.ui.home.TvHomeActivity -> activity.remoteFullscreen()
                            is com.iptvapp.ui.home.HomeActivity -> activity.remoteFullscreen()
                        }
                    }
                    is RemoteControlServer.Command.Guide -> if (dialog == null) front?.get()?.let { openGuide(it) }
                }
            }
        }
        scope.launch { RemoteControlServer.pairingNumber.collect { showPairingNumber(it) } }
    }

    private fun openGuide(activity: Activity) {
        when (activity) {
            is com.iptvapp.ui.guide.EpgTimelineActivity -> {}
            is com.iptvapp.ui.home.TvHomeActivity -> activity.remoteGuide()
            is com.iptvapp.ui.home.HomeActivity -> activity.remoteGuide()
            // The player, Settings and the rest: back to the home screen (closing what's over it),
            // which opens its guide.
            else -> {
                val home = if (activity.isLargeScreenDevice()) com.iptvapp.ui.home.TvHomeActivity::class.java
                    else com.iptvapp.ui.home.HomeActivity::class.java
                activity.startActivity(
                    Intent(activity, home)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(com.iptvapp.ui.home.TvHomeActivity.EXTRA_REMOTE_GUIDE, true)
                )
            }
        }
    }

    private suspend fun tune(app: Application, command: RemoteControlServer.Command.Tune) {
        val name = command.name
        val exact = if (command.providerTag != null && command.token != null && command.streamId > 0) {
            try {
                com.iptvapp.sync.LocalSyncManager.get(app).resolveTaggedChannel(command.token, command.providerTag, command.streamId, name)
            } catch (_: Exception) { null }
        } else null
        val activity = front?.get()
        if ((activity as? Tuner)?.remoteTune(name, exact) == true) return
        // Back to the TV home screen (closing whatever is over it), which plays it on resuming.
        RemoteControlServer.pendingTuneTarget = exact
        RemoteControlServer.pendingTune = name
        val context = activity ?: app
        // A paired car box with the phone layout goes back to that home screen, which plays it too.
        val home = if (context.isLargeScreenDevice()) com.iptvapp.ui.home.TvHomeActivity::class.java
            else com.iptvapp.ui.home.HomeActivity::class.java
        context.startActivity(
            Intent(context, home)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply { if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        )
    }

    // ── Pairing ─────────────────────────────────────────────────────────────

    /** Asks the person to compare the number with the phone's and pick Pair — with the TV's own
     * remote, so only someone in the room can let a phone in. */
    private fun showPairingNumber(prompt: RemoteControlServer.PairingPrompt?) {
        dismissDialog()
        if (prompt == null) return
        val number = prompt.number
        val activity = front?.get() ?: return
        val numberView = TextView(activity).apply {
            text = number
            textSize = 56f
            letterSpacing = 0.15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 24, 0, 24)
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("Pair a phone?")
            .setMessage("Pair only if the phone shows this same number:")
            .setView(numberView)
            .setPositiveButton("Pair") { _, _ -> RemoteControlServer.answerPairing(prompt.id, true) }
            .setNegativeButton("Cancel") { _, _ -> RemoteControlServer.answerPairing(prompt.id, false) }
            .setOnCancelListener { RemoteControlServer.answerPairing(prompt.id, false) }
            .show()
        expiryJob?.cancel()
        expiryJob = scope.launch {
            delay(RemoteControlServer.PAIRING_TTL_MS)
            if (RemoteControlServer.pairingNumber.value == prompt) RemoteControlServer.answerPairing(prompt.id, false, expired = true)
        }
    }

    private fun dismissDialog() {
        runCatching { dialog?.dismiss() }
        dialog = null
    }

    // ── Buttons ─────────────────────────────────────────────────────────────

    /** Presses [keyCode] in whichever of the app's windows has focus — a dialog or menu open over
     * the screen included — as the TV remote would. Apps can't inject real key presses, even into
     * their own windows, so the key goes to that window's root view; an arrow nothing used then
     * moves focus, which is what the system does with a real one. */
    private fun pressKey(activity: Activity, keyCode: Int) {
        val root = focusedRootView() ?: activity.window.decorView
        val t = SystemClock.uptimeMillis()
        val used = root.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
        root.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
        if (used) return
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> return
        }
        val focused = root.findFocus()
        if (focused == null) root.requestFocus(direction)
        else focused.focusSearch(direction)?.requestFocus(direction)
    }

    /** The app window with focus, from the window manager's own list of the app's windows; null
     * when that can't be read, and the screen gets the key. */
    @Suppress("UNCHECKED_CAST", "PrivateApi", "DiscouragedPrivateApi")
    private fun focusedRootView(): View? = try {
        val wmg = Class.forName("android.view.WindowManagerGlobal")
        val instance = wmg.getMethod("getInstance").invoke(null)
        val views = wmg.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>
        views.lastOrNull { it.hasWindowFocus() }
    } catch (e: Throwable) {
        null
    }
}
