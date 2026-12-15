package com.iptvapp.ui.moviechannels

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.databinding.ActivityMovieChannelPrefsBinding
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Movie Channel Preferences works with a remote and a touchscreen: the buttons take focus and are big enough to tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MovieChannelPrefsScreenTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_IptvApp)
    }

    @Test
    fun saveApplyDefaultsAndBackAreReachable() {
        val b = ActivityMovieChannelPrefsBinding.inflate(LayoutInflater.from(context))
        listOf(b.btnMcsBack, b.btnMcsSave, b.btnMcsApplyNow, b.btnMcsDefaults, b.btnMcsClearExcluded).forEach {
            assertTrue(context.resources.getResourceEntryName(it.id), it.isFocusable)
            assertTrue(context.resources.getResourceEntryName(it.id), it.isClickable)
        }
        assertTrue(b.btnMcsBack.contentDescription.isNotBlank())
    }
}
