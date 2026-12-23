package com.iptvapp.ui.cinematic

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Bundle
import android.text.method.TransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.TextView
import com.iptvapp.R
import com.iptvapp.util.AccessibilityContextWrapper

/**
 * What Cinematic's resources (res/…-mcc862) can't say, on every screen built as Cinematic: Classic's
 * spaced capital labels read as ordinary words, and pictures marked "cine_clip" get rounded corners.
 * Only how text is shown changes, never the text itself, so nothing that reads a label is affected.
 */
object CineSkin {

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (!AccessibilityContextWrapper.isCinematic(activity)) return
                val content = activity.findViewById<View>(android.R.id.content) ?: return
                val phone = CinePhone.on(activity)
                fun over() { soften(content); if (phone) CinePhoneSkin.apply(activity, content) }
                over()
                if (content.getTag(R.id.cine_skin_watch) != null) return
                content.setTag(R.id.cine_skin_watch, true)
                // Rows, chips and panels made later. Each label is only looked at once.
                content.viewTreeObserver.addOnGlobalLayoutListener { over() }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    internal fun soften(view: View) {
        if (view.visibility == View.GONE) return
        if (view is TextView) label(view)
        if (view.tag == CLIP && !view.clipToOutline) {
            view.outlineProvider = ViewOutlineProvider.BACKGROUND
            view.clipToOutline = true
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) soften(view.getChildAt(i))
    }

    private fun label(v: TextView) {
        if (v.getTag(R.id.cine_skinned) != null || v is EditText) return
        v.setTag(R.id.cine_skinned, true)
        // The spaced capitals are Classic's own labels. Names from a provider ("US| ESPN HD") aren't
        // styled that way, and stay as they come.
        val tab = v.parent is com.google.android.material.tabs.TabLayout.TabView
        if (v.letterSpacing <= 0f && !capitals(v) && v.id !in HEADINGS && !tab) return
        v.letterSpacing = 0f
        v.transformationMethod = Words
    }

    /** Android 9 and later say so; before that only the method doing it does (Android's or AppCompat's). */
    private fun capitals(v: TextView): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 28) v.isAllCaps
        else v.transformationMethod?.javaClass?.simpleName == "AllCapsTransformationMethod"

    /** Panel titles: plain text, but Classic writes its own in capitals. */
    private val HEADINGS = setOf(R.id.tvCatTitle, R.id.tvChanTitle)

    private object Words : TransformationMethod {
        override fun getTransformation(source: CharSequence?, view: View?): CharSequence {
            val s = source ?: return ""
            // Icons and coloured parts keep their marks.
            if (s is android.text.Spanned && s.getSpans(0, s.length, Any::class.java).isNotEmpty()) return s
            return words(s.toString())
        }
        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {}
    }

    /** "WHAT'S ON NOW" → "What's on now"; anything with a small letter in it, and names, unchanged. */
    fun words(text: String): String {
        OURS[text]?.let { return it }
        val letters = text.filter(Char::isLetter)
        if (letters.length < 2 || letters.any(Char::isLowerCase)) return text
        // A provider's category or channel.
        if ('|' in text || PROVIDER.containsMatchIn(text)) return text
        var first = true
        return WORD.replace(text) { m ->
            val w = m.value
            when {
                w in KEEP || w.any(Char::isDigit) -> { first = false; w }
                first -> { first = false; w.lowercase().replaceFirstChar(Char::uppercase) }
                else -> w.lowercase()
            }
        }
    }

    private const val CLIP = "cine_clip"
    private val PROVIDER = Regex("^[A-Z]{2,3}\\s?:")
    private val WORD = Regex("[\\p{L}\\p{N}'’]+")
    private val OURS = mapOf("LIVE" to "Live TV")
    private val KEEP = setOf(
        "TV", "EPG", "HD", "FHD", "UHD", "SD", "HDR", "USA", "US", "UK", "MKTV", "DVR", "DNS", "LCN", "VOD", "QR", "URL",
        "PIN", "CC", "ID", "OK", "AM", "PM", "IPTV", "M3U", "XMLTV", "PIP", "CPU", "RAM", "HTTPS", "HTTP", "LAN", "USB", "OSD", "I",
        "ESPN", "CNN", "NFL", "NBA", "MLB", "NHL", "UFC", "NCAA", "MLS", "WNBA", "PPV",
    )
}
