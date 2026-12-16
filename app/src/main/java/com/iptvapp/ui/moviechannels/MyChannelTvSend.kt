package com.iptvapp.ui.moviechannels

import android.app.Activity
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.handoff.Peer
import com.iptvapp.sync.LocalSyncResult

/**
 * Sending one of My Channels to a paired TV, shared by the My Channels list (SEND TO TV) and the
 * editor (SAVE & SEND TO TV): which TV, where it is, and what to say when it refuses.
 */
object MyChannelTvSend {

    /** Paired TVs this device can send to (none on a TV paired only with phones), by name. */
    fun pairedTvs(activity: Activity): List<Peer> =
        try { com.iptvapp.handoff.Handoff.registry(activity).all().filter { it.isTv }.sortedBy { it.label.lowercase() } } catch (_: Exception) { emptyList() }

    private fun openRemote(activity: Activity) =
        activity.startActivity(Intent(activity, com.iptvapp.ui.remote.RemoteActivity::class.java))

    /**
     * Picks the TV for [name]: the only paired one straight away, or one chosen from a list. With no
     * TV paired, or none whose address is known, says how to fix it and calls [onCancel].
     */
    fun chooseTv(activity: Activity, name: String, onCancel: () -> Unit = {}, onPicked: (tv: Peer, host: String, port: Int) -> Unit) {
        val tvs = pairedTvs(activity)
        fun go(tv: Peer) {
            // No known address: it goes by the online mailbox (see send).
            onPicked(tv, tv.lastHost.orEmpty(), if (tv.lastPort > 0) tv.lastPort else com.iptvapp.remote.RemoteControlServer.PORT)
        }
        when (tvs.size) {
            0 -> AlertDialog.Builder(activity)
                .setTitle("No paired TV")
                .setMessage("Open MKTV on your TV, then pair it from Remote on this phone. After that, Send to TV puts this channel on it.")
                .setPositiveButton("Open Remote") { _, _ -> openRemote(activity) }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { onCancel() }
                .show()
            1 -> go(tvs[0])
            else -> {
                var picked = false
                AlertDialog.Builder(activity)
                    .setTitle("Send \"$name\" to")
                    .setItems(tvs.map { it.label }.toTypedArray()) { _, i -> picked = true; go(tvs[i]) }
                    .setNegativeButton("Cancel", null)
                    .setOnDismissListener { if (!picked) onCancel() }
                    .show()
            }
        }
    }

    /** No answer, or one that may be from another device now at the saved address. */
    private val MAYBE_NOT_THIS_TV = setOf(0, 401, 404)

    /** The TV refused because it no longer knows this phone's pairing. */
    fun isNotPaired(res: LocalSyncResult): Boolean =
        !res.success && res.httpCode == 401 && res.refusal.equals("Not paired", ignoreCase = true)

    /**
     * When the TV doesn't recognize the pairing, offers to pair again (opens Remote) and returns
     * true; [onDone] runs when the message closes. Otherwise returns false and shows nothing.
     */
    fun offerRepair(activity: Activity, tv: Peer, res: LocalSyncResult, onDone: () -> Unit = {}): Boolean {
        if (!isNotPaired(res)) return false
        AlertDialog.Builder(activity)
            .setTitle("TV doesn't recognize this pairing")
            .setMessage("${tv.label} has forgotten this phone, so it didn't take the channel. Pair them again in Remote, then send it again.")
            .setPositiveButton("Re-pair TV") { _, _ -> openRemote(activity) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { onDone() }
            .show()
        return true
    }

    /**
     * Sends [channel] to [tv]: straight over Wi-Fi at [host] when the TV answers there, otherwise
     * (another network, TV off, address unknown) left in the online mailbox for the TV to add the
     * next time MKTV is open on it. Only answers that may not be from this TV go round: none, 401
     * (another TV now at the saved address says "Not paired", or this one's clock is off) and 404
     * (not MKTV at all). Any other refusal is this TV's and is shown as it is.
     */
    suspend fun send(activity: Activity, tv: Peer, host: String, port: Int, channel: CustomChannel): LocalSyncResult {
        val sync = com.iptvapp.sync.LocalSyncManager.get(activity)
        if (host.isNotBlank()) {
            val direct = sync.pushCustomChannel(host, port, tv.secret, channel)
            if (direct.success || direct.httpCode !in MAYBE_NOT_THIS_TV) return direct
            val mailed = sync.mailCustomChannel(tv.label, tv.secret, channel)
            return when {
                !isNotPaired(direct) -> mailed
                mailed.success -> mailed.copy(message = mailed.message + " If it doesn't show up, pair the TV again in Remote.")
                else -> direct
            }
        }
        return sync.mailCustomChannel(tv.label, tv.secret, channel)
    }
}
