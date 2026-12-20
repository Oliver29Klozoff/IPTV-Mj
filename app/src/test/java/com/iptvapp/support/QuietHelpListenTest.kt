package com.iptvapp.support

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** v8.50: no "Listening for help requests" notification unless the helper chose instant alerts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QuietHelpListenTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun saveHelped() = TrustedHelpers.save(ctx, TrustedHelp.Pair(secret = "a".repeat(64), label = "Living room TV", helper = true, addedAtMs = 1L))

    @Test fun offByDefaultEvenAfterUpgradingFromTheOldDefault() {
        // v8.47 stored "listen" = true (its default); that key no longer counts.
        ctx.getSharedPreferences("support_trusted", Context.MODE_PRIVATE).edit().putBoolean("listen", true).apply()
        assertFalse(TrustedHelpers.listening(ctx))
    }

    @Test fun startingQuietlyNeverStartsTheListener() {
        saveHelped()
        TrustedHelpers.startWatching(ctx)
        val started = shadowOf(app).nextStartedService
        assertTrue("no listener started: $started", started == null || started.component?.className != HelpListenService::class.java.name)
    }

    @Test fun optingInStartsItAndOptingOutStopsIt() {
        saveHelped()
        TrustedHelpers.setListening(ctx, true)
        assertTrue(TrustedHelpers.listening(ctx))
        val started = generateSequence { shadowOf(app).nextStartedService }.toList()
        assertTrue(started.any { it.component?.className == HelpListenService::class.java.name })
        TrustedHelpers.setListening(ctx, false)
        assertFalse(TrustedHelpers.listening(ctx))
        val stopped = shadowOf(app).nextStoppedService
        assertTrue(stopped?.component?.className == HelpListenService::class.java.name)
    }

    @Test fun aStickyRestartAfterUpdateStopsWithoutANotification() {
        saveHelped()
        val c = Robolectric.buildService(HelpListenService::class.java).create()
        c.get().onStartCommand(null, 0, 1)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertNull(shadowOf(c.get()).lastForegroundNotification)
    }
}
