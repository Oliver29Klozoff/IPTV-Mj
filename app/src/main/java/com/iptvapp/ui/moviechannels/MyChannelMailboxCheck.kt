package com.iptvapp.ui.moviechannels

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * On a TV: adds My Channels a paired phone sent while it couldn't reach this TV on Wi-Fi (the
 * online mailbox, see LocalSyncManager.collectMailbox). Every MKTV screen starts this: while one is
 * showing, the mailbox is checked when MKTV comes up (at most once a minute) and every five minutes
 * after. A device no phone has paired with (no Remote pairing secrets) never checks.
 */
object MyChannelMailboxCheck {
    private const val EVERY_MS = 5 * 60_000L
    private const val MIN_GAP_MS = 60_000L
    private const val TICK_MS = 60_000L
    @Volatile private var lastCheckMs = 0L

    /** Whether to check now: on coming up after [MIN_GAP_MS], else every [EVERY_MS]. */
    internal fun due(nowMs: Long, lastMs: Long, comingUp: Boolean): Boolean =
        nowMs < lastMs || nowMs - lastMs >= if (comingUp) MIN_GAP_MS else EVERY_MS

    fun start(activity: AppCompatActivity) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var comingUp = true
                while (true) {
                    val now = System.currentTimeMillis()
                    if (due(now, lastCheckMs, comingUp)) {
                        lastCheckMs = now
                        check(activity)
                    }
                    comingUp = false
                    delay(TICK_MS)
                }
            }
        }
    }

    private suspend fun check(activity: AppCompatActivity) {
        val secrets = withContext(Dispatchers.IO) {
            try { com.iptvapp.remote.RemoteControlServer.pairedTokens(activity) } catch (_: Exception) { emptySet() }
        }
        if (secrets.isEmpty()) return
        val results = try { com.iptvapp.sync.LocalSyncManager.get(activity).collectMailbox(secrets) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
        results.forEach { Toast.makeText(activity, it.message, Toast.LENGTH_LONG).show() }
    }
}
