package com.iptvapp.ui.home

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * Which screen a shared focus preview (LiveChannelPreviewPlayer, TilePreviewPlayer) belongs to.
 * Held weakly: the previews are app-wide singletons, and a strong reference kept a closed screen
 * (and its whole view tree) alive for as long as MKTV ran.
 */
internal class PreviewOwner {
    private var ref: WeakReference<Activity>? = null

    fun set(context: Context) {
        ref = activityOf(context)?.let { WeakReference(it) }
    }

    fun isOwnedBy(activity: Activity): Boolean = ref?.get() === activity

    fun clear() {
        ref = null
    }

    companion object {
        fun activityOf(context: Context): Activity? {
            var c: Context? = context
            while (c is ContextWrapper) {
                if (c is Activity) return c
                c = c.baseContext
            }
            return null
        }

        /** Stops a screen's previews whenever that screen goes out of sight. */
        fun install(app: Application) {
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStopped(activity: Activity) {
                    LiveChannelPreviewPlayer.onScreenStopped(activity)
                    TilePreviewPlayer.onScreenStopped(activity)
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityResumed(activity: Activity) {}
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            })
        }
    }
}
