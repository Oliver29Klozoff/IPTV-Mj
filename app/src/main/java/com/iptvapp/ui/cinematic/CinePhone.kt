package com.iptvapp.ui.cinematic

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import com.iptvapp.remote.CarBoxPairing
import com.iptvapp.util.AccessibilityContextWrapper
import com.iptvapp.util.isLargeScreenDevice

/**
 * Cinematic on a phone: its own frame (a bar at the bottom, artwork from edge to edge) and its own
 * layouts, in res/…-mcc862-mnc862. TVs, tablets and car boxes keep the Cinematic they have.
 */
object CinePhone {

    /**
     * A phone held in the hand. A car box runs the phone's screens too, but its screen is wide by
     * nature; a phone's is tall, and only wide while it is turned.
     */
    fun isPhone(context: Context): Boolean {
        if (context.isLargeScreenDevice() || CarBoxPairing.isEnabled(context)) return false
        // Not the car ui mode: a phone is in it too while it navigates.
        val television = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
        if (television || context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return false
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        val size = Point()
        @Suppress("DEPRECATION") display.getRealSize(size)
        val turned = display.rotation == Surface.ROTATION_90 || display.rotation == Surface.ROTATION_270
        return if (turned) size.x >= size.y else size.y >= size.x
    }

    /** [context]'s screen was built for a phone in Cinematic. */
    fun on(context: Context): Boolean = AccessibilityContextWrapper.isCinePhone(context)

    /** A turned phone's camera is at one side: [root]'s content starts beside it, on its own background. */
    fun keepClear(root: android.view.View) = androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val cut = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
        if (v.paddingLeft != cut.left || v.paddingRight != cut.right) v.setPadding(cut.left, 0, cut.right, 0)
        insets
    }

    private var made: Pair<java.lang.ref.WeakReference<Context>, CineStyle>? = null

    /** The profile's colours for [context]'s screen; the same one again until they change (rows ask often). */
    fun style(context: Context): CineStyle {
        val prefs = com.iptvapp.data.local.PreferencesManager(context.applicationContext ?: context)
        val theme = prefs.baseThemeNow()
        val accent = com.iptvapp.util.RackAccent.now(prefs)
        made?.let { (of, s) -> if (of.get() === context && s.theme == theme && s.accent == accent) return s }
        return CineStyle(context, theme, accent).also { made = java.lang.ref.WeakReference(context) to it }
    }
}
