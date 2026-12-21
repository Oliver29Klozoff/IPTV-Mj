package com.iptvapp.data.setup

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.iptvapp.handoff.Handoff
import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.handoff.HandoffRejected
import com.iptvapp.handoff.Peer
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File

/**
 * Easy Transfer between paired devices: sending a setup ([send]) and the receiving end of the
 * paired-device channel ([answer], called by Handoff for the setup message types). Same Wi-Fi only:
 * there is no relay, so off the home network a setup goes as a file instead.
 */
object SetupLink {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun setupBridge(): SetupBridge
    }

    fun bridge(context: Context): SetupBridge = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).setupBridge()

    @Volatile private var inboxInstance: SetupInbox? = null

    fun inbox(context: Context): SetupInbox = inboxInstance ?: synchronized(this) {
        inboxInstance ?: SetupInbox(File(context.applicationContext.filesDir, "setup/inbox")).also { inboxInstance = it }
    }

    // ── Receiving ───────────────────────────────────────────────────────────────

    private val TX = Regex("[0-9a-f]{32}")

    /** One setup message from paired device [peer] (already authenticated by its pairing). */
    fun answer(context: Context, type: String, m: JSONObject, peer: Peer): JSONObject {
        val tx = m.optString("tx").takeIf { TX.matches(it) } ?: throw HandoffRejected("tx")
        val inbox = inbox(context)
        return when (type) {
            SetupWire.OFFER -> {
                val size = (m.opt("size") as? Number)?.toInt() ?: throw HandoffRejected("size")
                val parts = (m.opt("parts") as? Number)?.toInt() ?: throw HandoffRejected("parts")
                inbox.offer(peer.deviceId, tx, size, parts, m.optString("sha"), busy = bridge(context).applier.busy)
            }
            SetupWire.PART -> {
                val index = (m.opt("i") as? Number)?.toInt() ?: throw HandoffRejected("i")
                val data = m.optString("d").takeIf { it.length in 1..(SetupWire.CHUNK * 2) } ?: throw HandoffRejected("d")
                inbox.part(peer.deviceId, tx, index, data, peer.label) { present(context, it) }
            }
            SetupWire.STATUS -> inbox.status(peer.deviceId, tx)
            else -> throw HandoffRejected("type")
        }
    }

    /** A setup arrived: open its preview when MKTV is on screen, else a notice (phones). Never applied here. */
    private fun present(context: Context, e: SetupInbox.Entry) {
        val c = context.applicationContext
        val open = com.iptvapp.ui.setup.EasyTransferActivity.inboxIntent(c, e.tx)
        if (Handoff.inForeground) {
            if (runCatching { c.startActivity(open) }.isSuccess) return
        }
        if (Handoff.isTv(c)) return // waits in Easy Transfer's inbox
        val nm = NotificationManagerCompat.from(c)
        if (!nm.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 26) {
            val sys = c.getSystemService(NotificationManager::class.java)
            if (sys.getNotificationChannel(CHANNEL) == null) {
                sys.createNotificationChannel(NotificationChannel(CHANNEL, "Setups from your other devices", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
        val tap = PendingIntent.getActivity(c, e.tx.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("A setup from ${e.peerName} is waiting")
            .setContentText("Open it to see what it would change. Nothing changes until you say so.")
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        try { nm.notify(NOTIFICATION_TAG, e.tx.hashCode(), n) } catch (_: SecurityException) {}
    }

    const val CHANNEL = "setup_incoming"
    const val NOTIFICATION_TAG = "setup"

    // ── Sending ─────────────────────────────────────────────────────────────────

    sealed class SendResult {
        /** Delivered; the other device shows it. [tx] follows its answer. */
        data class Delivered(val tx: String) : SendResult()
        data class Failed(val reason: String) : SendResult()
    }

    /** Sends [pkg] (made for [peer], see SetupBridge.build) to [peer]; [progress] gets (parts sent, parts). */
    suspend fun send(context: Context, peer: Peer, pkg: SetupPackage, progress: (Int, Int) -> Unit = { _, _ -> }): SendResult {
        val c = context.applicationContext
        val unreachable = SendResult.Failed(
            "Couldn't reach ${peer.label}. Both devices need MKTV open on the same Wi-Fi. Away from home? Save a setup file instead.",
        )
        val target = if (peer.deviceId.isEmpty()) Handoff.hello(c, peer) ?: return unreachable else peer
        val bytes = SetupWire.gzip(SetupCodec.encode(pkg).toString())
        if (bytes.size > SetupWire.MAX_WIRE_BYTES) return SendResult.Failed("This setup is too big to send over Wi-Fi. Save it as a file instead.")
        val tx = HandoffCrypto.randomHex(16)
        val parts = SetupWire.parts(bytes)
        val client = Handoff.client(c)
        val offer = JSONObject().put("t", SetupWire.OFFER).put("tx", tx).put("size", bytes.size).put("parts", parts.size)
            .put("sha", SetupWire.sha256(bytes))
        val ready = client.send(target, SetupWire.OFFER, offer) ?: return unreachable
        if (ready.optString("state") != "ready") return SendResult.Failed(reasonOf(ready, target))
        progress(0, parts.size)
        for ((i, p) in parts.withIndex()) {
            val msg = JSONObject().put("t", SetupWire.PART).put("tx", tx).put("i", i).put("d", SetupWire.b64(p))
            var reply: JSONObject? = null
            for (attempt in 0 until 3) {
                reply = client.send(target, SetupWire.PART, msg)
                if (reply != null) break
                delay(400L * (attempt + 1))
            }
            reply ?: return unreachable
            when (reply.optString("state")) {
                "more" -> progress(i + 1, parts.size)
                "received" -> { progress(parts.size, parts.size); return SendResult.Delivered(tx) }
                else -> return SendResult.Failed(reasonOf(reply, target))
            }
        }
        return SendResult.Failed("${target.label} didn't take the whole setup. Try again.")
    }

    /** What the other device did with delivery [tx]: "waiting", "applied", "declined", "gone" or null (unreachable). */
    suspend fun status(context: Context, peer: Peer, tx: String): Pair<String, String>? {
        val r = Handoff.client(context.applicationContext).send(peer, SetupWire.STATUS, JSONObject().put("t", SetupWire.STATUS).put("tx", tx)) ?: return null
        return r.optString("state") to r.optString("note")
    }

    private fun reasonOf(reply: JSONObject, peer: Peer): String =
        reply.optString("reason").takeIf { it.isNotBlank() && !SetupText.looksLikeLink(it) }?.let { SetupText.clean(it, 200) }
            ?: "${peer.label} didn't take the setup."
}
