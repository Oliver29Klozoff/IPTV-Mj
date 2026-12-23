package com.iptvapp.ui

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.util.AccessibilityContextWrapper

/**
 * Every MKTV screen. It is built at the text size chosen in Settings → Accessibility, and
 * remembers which settings it was built with ([builtWith]) so AccessibilityEngine can rebuild it
 * once when those change while it was in the background.
 */
abstract class MktvActivity : AppCompatActivity() {

    /**
     * False on screens that are playing something (player, multi-view, mosaic): rebuilding them
     * would lose the channel and position, so they get a new text size the next time they open.
     */
    open val rebuildsForTextSize: Boolean get() = true

    /** PreferencesManager.screenSignature this screen was built with. */
    var builtWith: String? = null
        private set

    override fun attachBaseContext(newBase: Context) {
        val prefs = PreferencesManager(newBase.applicationContext ?: newBase)
        val settings = try {
            prefs.accessibilityNow()
        } catch (_: Exception) {
            null
        }
        builtWith = settings?.let { prefs.screenSignature(it) }
        val cinematic = settings != null && prefs.interfaceModeNow() == com.iptvapp.data.theme.InterfaceMode.CINEMATIC
        val phone = cinematic && com.iptvapp.ui.cinematic.CinePhone.isPhone(newBase)
        super.attachBaseContext(AccessibilityContextWrapper.wrap(newBase, settings?.textSize?.scale ?: 1.0f, cinematic, phone))
    }

    /**
     * The screen this is on. A context made for another text size or interface (attachBaseContext)
     * isn't tied to one, and Android 11 and later throw when it is asked: the window's own is it.
     */
    @android.annotation.TargetApi(android.os.Build.VERSION_CODES.R)
    @Suppress("DEPRECATION")
    override fun getDisplay(): android.view.Display? =
        try { super.getDisplay() } catch (_: UnsupportedOperationException) { windowManager.defaultDisplay }

    /**
     * Holding BACK ends Family Support at once. It's checked in the window's own key callback,
     * ahead of any screen's dispatchKeyEvent, so no screen can swallow it.
     */
    override fun onPostCreate(savedInstanceState: android.os.Bundle?) {
        super.onPostCreate(savedInstanceState)
        val inner = window.callback
        if (inner != null && inner !is SupportKeyCallback) window.callback = SupportKeyCallback(inner)
    }

    private class SupportKeyCallback(private val inner: android.view.Window.Callback) : android.view.Window.Callback by inner {
        override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
            com.iptvapp.support.FamilySupport.filterKey(event, inner::dispatchKeyEvent)
    }

    // Interactive Screensaver: every key, touch and remote press counts as someone being there,
    // and only a screen in front can start it (ScreensaverGate).
    override fun onUserInteraction() {
        super.onUserInteraction()
        com.iptvapp.screensaver.ScreensaverGate.onInput()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Time spent in a dialog or menu counts too: the wait starts again when it closes.
        if (hasFocus) com.iptvapp.screensaver.ScreensaverGate.onInput()
    }

    override fun onResume() {
        super.onResume()
        com.iptvapp.screensaver.ScreensaverGate.onResumed(this)
    }

    override fun onPause() {
        com.iptvapp.screensaver.ScreensaverGate.onPaused(this)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // My Channels a paired phone left online while it couldn't reach this TV on Wi-Fi: checked
        // on whatever screen is up (a TV mostly sits on the player).
        com.iptvapp.ui.moviechannels.MyChannelMailboxCheck.start(this)
    }
}
