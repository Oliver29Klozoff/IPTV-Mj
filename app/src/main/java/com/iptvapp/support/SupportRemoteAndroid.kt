package com.iptvapp.support

import android.app.Activity
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Remote Control on the person's device: MKTV's front screen read out as text, and a helper's keys
 * and taps applied to that screen only.
 *
 * - Keys go to the activity itself, never to a dialog or another app. A question on screen (our own
 *   Yes/No, a Log out confirmation) can only be answered with the person's own remote or finger.
 * - The login screen, the Family Support screen, and any screen showing a password field are off
 *   limits: no keys, no text.
 * - Selecting something that logs out, deletes, clears, resets or restores is asked about first.
 * - Text in fields is never read out, and Back can't close MKTV's last screen.
 */
object SupportRemoteAndroid {
    private var screenId = 0
    private var last: SupportScreen? = null
    /** The screen [last] was read from: a new copy of a screen gets a new id. */
    private var lastActivity: WeakReference<Activity>? = null
    private var views: List<WeakReference<View>> = emptyList()
    /** Asked-about presses: the view and the words it showed when they were asked. */
    private val pending = HashMap<String, Pair<WeakReference<View>, String>>()
    /** Logins, passwords and server addresses to hide; null until loaded (nothing is shared then). */
    @Volatile var privateWords: List<String>? = null

    private val SENSITIVE = Regex(
        """(?i)\b(log ?out|sign ?out|delete|remove|clear|reset|restore|forget|uninstall|wipe|erase|factory|""" +
            """password|passcode|log ?in|sign ?in|credentials?|server (?:url|address)|edit provider|add provider)\b"""
    )

    /** Why the front screen can't be used now, or null when it can. */
    private fun lock(activity: Activity?, ignoreFocus: Boolean = false): String? {
        if (activity == null) return "MKTV isn't on their screen right now."
        if (privateWords == null) return "MKTV is still getting ready to share their screen. Try again in a moment."
        if (activity is FamilySupport.ShowsSupport) return "They're on the Family Support screen. They need to leave it for you to move around."
        if (activity is com.iptvapp.ui.login.LoginActivity) return "Their login screen is open. They need to do this themselves."
        if (!ignoreFocus && !activity.hasWindowFocus()) return "Something is open on their screen that only they can answer."
        if (hasPassword(activity.window.decorView)) return "A password field is open on their screen. They need to do this themselves."
        return null
    }

    private fun hasPassword(v: View): Boolean {
        if (!v.isShown) return false
        if (v is EditText) {
            val variation = v.inputType and InputType.TYPE_MASK_VARIATION
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) if (hasPassword(v.getChildAt(i))) return true
        return false
    }

    /** The screen, as text. */
    fun screen(): SupportScreen {
        val activity = FamilySupport.frontActivity()
        val why = lock(activity)
        val name = activity?.let { screenName(it) } ?: "MKTV"
        val found = mutableListOf<Pair<View, String>>()
        if (why == null) collect(activity!!.window.decorView, found)
        val focused = activity?.window?.decorView?.findFocus()
        val sorted = found.sortedWith(compareBy({ top(it.first) }, { left(it.first) })).take(SupportScreen.MAX_ITEMS)
        val items = sorted.map { (v, label) -> SupportScreen.Item(label, v === focused || v.hasFocus()) }
        val candidate = SupportScreen(screenId, name, items, why)
        // Same words on new views (a new copy of the screen, a rebuilt list) is a new screen too.
        val sameViews = views.size == sorted.size && sorted.indices.all { views[it].get() === sorted[it].first }
        if (!candidate.sameAs(last) || lastActivity?.get() !== activity || !sameViews) {
            screenId++
            last = candidate.copy(id = screenId)
            lastActivity = activity?.let { WeakReference(it) }
            views = sorted.map { WeakReference(it.first) }
        }
        return last!!
    }

    private fun top(v: View): Int { val r = IntArray(2); v.getLocationOnScreen(r); return r[1] }
    private fun left(v: View): Int { val r = IntArray(2); v.getLocationOnScreen(r); return r[0] }

    private fun collect(v: View, out: MutableList<Pair<View, String>>) {
        if (!v.isShown || out.size >= SupportScreen.MAX_ITEMS * 2) return
        val r = Rect()
        if (!v.getGlobalVisibleRect(r) || r.isEmpty) return
        if (v.tag == "family_support_bar") return
        val actionable = (v.isFocusable || v.isClickable) && v.isEnabled
        if (actionable) {
            val label = label(v)
            if (label.isNotEmpty()) { out += v to label; return }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
    }

    /** What a view says: its text, its description, or the first texts inside it. Never a field's contents. */
    private fun label(v: View): String {
        var t = rawLabel(v)
        for (w in privateWords.orEmpty()) {
            // A login of one or two letters is hidden where it stands alone, not inside other words.
            t = if (w.length >= 3) t.replace(w, "[hidden]", ignoreCase = true)
            else t.replace(Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE), "[hidden]")
        }
        return SupportText.clean(t, SupportScreen.MAX_LABEL)
    }

    /** The words as on screen, before logins are hidden: only checked here, never sent. */
    private fun rawLabel(v: View): String {
        val raw = when {
            v is EditText -> "Text box" + (v.hint?.let { ": $it" } ?: "")
            v is TextView && !v.text.isNullOrBlank() -> v.text.toString()
            !v.contentDescription.isNullOrBlank() -> v.contentDescription.toString()
            v is ViewGroup -> texts(v).take(3).joinToString(" · ")
            else -> ""
        }
        return raw.replace('\n', ' ')
    }

    private fun texts(g: ViewGroup): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (!v.isShown || out.size >= 3) return
            when {
                v is EditText -> Unit
                v is TextView && !v.text.isNullOrBlank() -> out += v.text.toString()
                v is ViewGroup -> for (i in 0 until v.childCount) walk(v.getChildAt(i))
                !v.contentDescription.isNullOrBlank() -> out += v.contentDescription.toString()
            }
        }
        walk(g)
        return out
    }

    private fun screenName(a: Activity): String = when (a.javaClass.simpleName) {
        "HomeActivity", "TvHomeActivity" -> "Home"
        "PlayerActivity" -> "Player"
        "SettingsActivity" -> "Settings"
        "EpgTimelineActivity" -> "TV Guide"
        "EpgHealthActivity" -> "Guide Health"
        "SearchActivity" -> "Search"
        "MovieChannelsActivity" -> "Movie Channels"
        "SportsActivity" -> "Sports"
        else -> a.javaClass.simpleName.removeSuffix("Activity").replace(Regex("([a-z])([A-Z])"), "$1 $2")
    }

    private fun sensitive(v: View): String? {
        val label = label(v)
        val id = try { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "" } catch (_: Exception) { "" }
        val idWords = id.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ')
        // The unhidden words: a login that happens to be "delete" mustn't hide a Delete button.
        val words = rawLabel(v)
        return if (SENSITIVE.containsMatchIn(words) || SENSITIVE.containsMatchIn(idWords)) label.ifEmpty { "that" } else null
    }

    private fun confirmFor(v: View, label: String): PressResult {
        val token = com.iptvapp.handoff.HandoffCrypto.randomHex(8)
        if (pending.size > 8) pending.clear()
        pending[token] = WeakReference(v) to label(v)
        return PressResult.Confirm(label, token)
    }

    fun press(key: SupportKey): PressResult {
        val activity = FamilySupport.frontActivity()
        lock(activity)?.let { return PressResult.Refused(it) }
        activity!!
        val code = when (key) {
            SupportKey.UP -> KeyEvent.KEYCODE_DPAD_UP
            SupportKey.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            SupportKey.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            SupportKey.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            SupportKey.OK -> KeyEvent.KEYCODE_DPAD_CENTER
            SupportKey.BACK -> KeyEvent.KEYCODE_BACK
            SupportKey.MENU -> KeyEvent.KEYCODE_MENU
            SupportKey.CH_UP -> KeyEvent.KEYCODE_CHANNEL_UP
            SupportKey.CH_DOWN -> KeyEvent.KEYCODE_CHANNEL_DOWN
            SupportKey.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> KeyEvent.KEYCODE_0 + key.wire.toInt()
        }
        if (key == SupportKey.BACK && activity.isTaskRoot) return PressResult.Refused("Back would close MKTV on their screen, so it wasn't pressed.")
        val focused = activity.window.decorView.findFocus()
        val typing = key == SupportKey.OK || key.wire.length == 1 && key.wire[0].isDigit()
        if (typing && focused is EditText) return PressResult.Refused("Typing is something they need to do themselves.")
        if (key == SupportKey.OK && focused != null) sensitive(focused)?.let { return confirmFor(focused, it) }
        val t = SystemClock.uptimeMillis()
        val used = activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        activity.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        if (!used) {
            val direction = when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                else -> return PressResult.Done
            }
            val root = activity.window.decorView
            val focused = root.findFocus()
            if (focused == null) root.requestFocus(direction) else focused.focusSearch(direction)?.requestFocus(direction)
        }
        return PressResult.Done
    }

    fun tap(id: Int, index: Int): PressResult {
        val activity = FamilySupport.frontActivity()
        lock(activity)?.let { return PressResult.Refused(it) }
        val seen = last
        if (seen == null || id != seen.id) return PressResult.Refused("Their screen changed. Try again.")
        // Read it again now: the item must still be the one the helper picked.
        // Only where the focus sits may differ; the same screen with the same items, or no tap.
        val seenActivity = lastActivity?.get()
        val seenView = views.getOrNull(index)?.get()
        val now = screen()
        val same = now.id == seen.id || (lastActivity?.get() === seenActivity && now.name == seen.name &&
            now.items.map { it.label } == seen.items.map { it.label })
        if (!same) return PressResult.Refused("Their screen changed. Try again.")
        val v = views.getOrNull(index)?.get()
        // A rebuilt list can show the same words on other items: it must be the very view they saw.
        if (v !== seenView) return PressResult.Refused("Their screen changed. Try again.")
        if (v == null || !v.isShown || !v.isEnabled) return PressResult.Refused("That's no longer on their screen.")
        if (v is EditText) return PressResult.Refused("Typing is something they need to do themselves.")
        sensitive(v)?.let { return confirmFor(v, it) }
        select(v)
        return PressResult.Done
    }

    fun confirm(token: String): String? {
        val (ref, shown) = pending.remove(token) ?: return "That's no longer on their screen."
        val v = ref.get() ?: return "That's no longer on their screen."
        // They said yes to what it said then; if it says something else now, that's not it.
        if (label(v) != shown) return "That changed on their screen. Try again."
        val activity = FamilySupport.frontActivity()
        if (activity == null || v.rootView !== activity.window.decorView || !v.isShown || !v.isEnabled) return "That's no longer on their screen."
        // The screen may have changed while they were asked (a password field, a login). Their own
        // Yes/No may still be closing, so window focus isn't checked here.
        lock(activity, ignoreFocus = true)?.let { return it }
        select(v)
        return null
    }

    private fun select(v: View) {
        v.requestFocus()
        if (v.isClickable) v.performClick()
        else {
            val t = SystemClock.uptimeMillis()
            v.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            v.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        }
    }
}
