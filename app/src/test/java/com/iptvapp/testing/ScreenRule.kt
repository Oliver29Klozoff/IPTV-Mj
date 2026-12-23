package com.iptvapp.testing

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.junit.rules.ExternalResource
import org.robolectric.android.controller.ActivityController

/**
 * Closes every screen a test opened. Tests share one process, and AppCompat keeps a list of open
 * screens: the next test to start the real IptvApplication (which forces the dark theme) had the
 * ones left behind rebuilt in the middle of its own launch, and failed for them.
 */
class ScreenRule : ExternalResource() {
    private val open = mutableListOf<ActivityController<*>>()

    fun <T : Activity> track(c: ActivityController<T>): ActivityController<T> = c.also { open += it }

    override fun after() {
        closeAll()
        // An error some service of Google's threw in the background (a test has none of them) is
        // handed to whichever test uses runTest next, in any class, and fails that one instead.
        // Asked for here, it is told and done with.
        runCatching { kotlinx.coroutines.test.runTest { } }
    }

    fun closeAll() {
        for (c in open.asReversed()) {
            val a = c.get()
            if (a.isDestroyed) continue
            val state = (a as? LifecycleOwner)?.lifecycle?.currentState ?: Lifecycle.State.RESUMED
            // It never got through its own onCreate: that failure is the one to see.
            if (state == Lifecycle.State.INITIALIZED) continue
            if (state.isAtLeast(Lifecycle.State.RESUMED)) c.pause()
            if (state.isAtLeast(Lifecycle.State.STARTED)) c.stop()
            c.destroy()
        }
        open.clear()
    }
}
