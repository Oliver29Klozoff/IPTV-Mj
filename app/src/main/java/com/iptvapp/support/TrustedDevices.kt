package com.iptvapp.support

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.iptvapp.BuildConfig
import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.support.DeviceHealth.MessageKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Device Center on Android (v8.48), on top of trusted helpers ([TrustedHelpers]).
 *
 * The person's device: publishes a health summary only to helpers it chose to share with
 * (off by default), at most every 30 minutes when something changed and every 12 hours
 * otherwise, with back-off after failures. It reads its helpers' requests, tips and update
 * suggestions while MKTV is open and shows them; nothing runs without the person's yes.
 *
 * The helper's phone: reads the one latest summary of each device (no history in Firestore),
 * judges it ([DeviceHealth]), sends optional alerts, and keeps a local support history.
 *
 * All mail goes through the existing mailboxes rules, locked per purpose (TrustedHelp.Purpose).
 */
object TrustedDevices {
    private const val PREFS = "device_center"
    private const val MAILBOXES = "mailboxes"
    private const val ITEMS = "items"
    const val CHANNEL_HEALTH = "device_health"
    const val EXTRA_DEVICE = "device_center_device"
    private const val WORK = "device_health_share"
    private const val VERSION_URL = "https://raw.githubusercontent.com/Oliver29Klozoff/IPTV-Mj/main/version.json"

    /** Publishing rules on the person's device. */
    const val PUBLISH_CHANGED_MS = 30 * 60_000L
    const val PUBLISH_ANYWAY_MS = 12 * 3_600_000L
    /** Helper's phone: health is read for alerts at most this often; Device Center refreshes on open. */
    const val POLL_MS = 2 * 3_600_000L
    const val OPEN_REFRESH_MS = 5 * 60_000L
    const val QUOTA_BACKOFF_MS = 60 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val publishing = Mutex()
    private val reading = Mutex()
    private val inbox = Mutex()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun items(box: String) = FirebaseFirestore.getInstance().collection(MAILBOXES).document(box).collection(ITEMS)

    private fun mailMap(m: TrustedHelp.Mail, expiresAtMs: Long) = mapOf(
        "v" to 1, "n" to m.nonceHex, "c" to m.cipherHex, "at" to m.sentAtMs, "exp" to Timestamp(Date(expiresAtMs)),
    )

    private fun mailOf(box: String, d: com.google.firebase.firestore.DocumentSnapshot) =
        TrustedHelp.Mail(box, d.id, d.getString("n") ?: "", d.getString("c") ?: "", d.getLong("at") ?: 0L)

    private fun quota(e: Exception) = e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED

    fun deviceType(c: Context): String {
        val ui = try { (c.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType } catch (_: Exception) { 0 }
        return when {
            ui == Configuration.UI_MODE_TYPE_CAR -> "Car"
            ui == Configuration.UI_MODE_TYPE_TELEVISION || c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) -> "TV"
            c.resources.configuration.smallestScreenWidthDp >= 600 -> "Tablet"
            else -> "Phone"
        }
    }

    // ── the person's device: sharing ─────────────────────────────────────────

    /** Turns health sharing for one helper on or off. Off sends "sharing off" in place of the summary. */
    fun setSharing(c: Context, secret: String, on: Boolean) {
        val app = c.applicationContext
        TrustedHelpers.update(app, secret) { it.copy(shareHealth = on) }
        prefs(app).edit().remove("pub_$secret").remove("pubd_$secret").remove("pubb_$secret").apply()
        setWithdrawal(app, secret, if (on) null else "off")
        scheduleSharing(app)
        scope.launch { if (on) publish(app, force = true) else publishing.withLock { withdraw(app) } }
    }

    /**
     * Withdrawals still to do, kept until Firestore confirms them: "off" puts the bare sharing-off
     * note in place of the summary, "del" deletes it (helper removed). Retried by the next publish
     * run, the retry job and the 12-hour job, so a failed write can't leave an old report readable.
     */
    /** Whether a withdrawal still has to reach Firestore. */
    fun withdrawalsPending(c: Context): Boolean = withdrawals(c).isNotEmpty()

    private fun withdrawals(c: Context): Map<String, String> =
        prefs(c).getStringSet("withdraw", emptySet()).orEmpty().mapNotNull { e ->
            e.split('|').takeIf { it.size == 2 && TrustedHelp.isSecret(it[0]) }?.let { it[0] to it[1] }
        }.toMap()

    @Synchronized
    private fun setWithdrawal(c: Context, secret: String, mode: String?) {
        val map = withdrawals(c).toMutableMap()
        if (mode == null) map.remove(secret) else map[secret] = mode
        prefs(c).edit().putStringSet("withdraw", map.map { "${it.key}|${it.value}" }.toSet()).apply()
    }

    /** Does the withdrawals; call holding [publishing]. */
    private suspend fun withdraw(app: Context) {
        for ((secret, mode) in withdrawals(app)) {
            val pair = TrustedHelpers.helpers(app).firstOrNull { it.secret == secret }
            // Turned back on before "off" landed: nothing to withdraw. A removal always deletes.
            if (mode == "off" && pair != null && pair.shareHealth) { setWithdrawal(app, secret, null); continue }
            val ok = if (mode == "off" && pair != null) putHealth(app, pair, offSummary()) == null else deleteHealth(secret)
            if (ok) setWithdrawal(app, secret, null) else retryAt(app, 30 * 60_000L)
        }
    }

    private suspend fun deleteHealth(secret: String): Boolean = try {
        TrustedHelpers.signIn()
        withTimeoutOrNull(15_000L) {
            items(TrustedHelp.box(secret, TrustedHelp.Purpose.HEALTH)).document(TrustedHelp.healthItemId(secret)).delete().await()
            true
        } ?: false
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        false
    }

    /** The person removed this helper: their summary goes, and nothing more is sent. */
    fun forgetHelper(c: Context, p: TrustedHelp.Pair) {
        val app = c.applicationContext
        prefs(app).edit().remove("pub_${p.secret}").remove("pubd_${p.secret}").remove("pubb_${p.secret}").apply()
        setWithdrawal(app, p.secret, "del")
        scope.launch { publishing.withLock { withdraw(app) } }
        scheduleSharing(app)
    }

    fun scheduleSharing(c: Context) {
        val app = c.applicationContext
        val wm = try { WorkManager.getInstance(app) } catch (_: Exception) { return }
        if (TrustedHelpers.helpers(app).any { it.shareHealth } || withdrawals(app).isNotEmpty()) {
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<HealthShareWorker>(12, TimeUnit.HOURS).build())
        } else {
            wm.cancelUniqueWork(WORK)
        }
    }

    /** Sharing off: only the marker, no device details at all. */
    private fun offSummary() = DeviceHealth.Summary(false, 0, "", "", "", null, System.currentTimeMillis())

    private suspend fun summary(c: Context): DeviceHealth.Summary {
        val report = try {
            AndroidSupportExecutor(c).healthReport()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
        return DeviceHealth.Summary(true, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, deviceType(c),
            AndroidSupportExecutor.deviceName(), report, System.currentTimeMillis())
    }

    /** What decides whether a summary is worth sending again before 12 hours are up. */
    private fun digest(s: DeviceHealth.Summary) = DeviceHealth.digest(s)

    /**
     * Sends the summary to each helper that may have it, when it's due: [force] (just turned
     * on), changed and 30 minutes since the last, or 12 hours since the last. Failures back off
     * (30 min doubling to a day); a full quota backs off an hour.
     */
    suspend fun publish(c: Context, force: Boolean = false) = publishing.withLock {
        val app = c.applicationContext
        if (withdrawals(app).isNotEmpty()) withdraw(app)
        val sharing = TrustedHelpers.helpers(app).filter { it.shareHealth }
        if (sharing.isEmpty()) return@withLock
        val now = System.currentTimeMillis()
        val p0 = prefs(app)
        val due = sharing.filter { force || now >= p0.getLong("pubb_${it.secret}", 0L) }
        if (due.isEmpty()) return@withLock
        val s = summary(app)
        val d = digest(s)
        for (p in due) {
            val last = p0.getLong("pub_${p.secret}", 0L)
            val changed = p0.getString("pubd_${p.secret}", null) != d
            val wanted = force || (changed && now - last >= PUBLISH_CHANGED_MS) || now - last >= PUBLISH_ANYWAY_MS
            if (!wanted) continue
            // Sharing may have been turned off or the helper removed while the summary was built.
            if (TrustedHelpers.helpers(app).none { it.secret == p.secret && it.shareHealth }) continue
            val ok = putHealth(app, p, s)
            val e = p0.edit()
            if (ok == null) {
                e.putLong("pub_${p.secret}", now).putString("pubd_${p.secret}", d).remove("pubf_${p.secret}").remove("pubb_${p.secret}")
            } else {
                val fails = p0.getInt("pubf_${p.secret}", 0) + 1
                val wait = if (ok) QUOTA_BACKOFF_MS else minOf(24 * 3_600_000L, 30 * 60_000L shl minOf(fails - 1, 6))
                e.putInt("pubf_${p.secret}", fails).putLong("pubb_${p.secret}", now + wait)
                retryAt(app, wait)
            }
            e.apply()
        }
    }

    /** One more try when a back-off ends, even with MKTV closed (the 12-hour job is the backstop). */
    private fun retryAt(c: Context, delayMs: Long) {
        try {
            WorkManager.getInstance(c).enqueueUniqueWork("device_health_retry", androidx.work.ExistingWorkPolicy.REPLACE,
                androidx.work.OneTimeWorkRequestBuilder<HealthShareWorker>().setInitialDelay(delayMs + 5_000L, TimeUnit.MILLISECONDS).build())
        } catch (_: IllegalStateException) { }
    }

    /** Replaces the one health item. Null when it worked; otherwise true for a full quota. */
    private suspend fun putHealth(c: Context, p: TrustedHelp.Pair, s: DeviceHealth.Summary): Boolean? = try {
        TrustedHelpers.signIn()
        val now = System.currentTimeMillis()
        val m = TrustedHelp.sealMail(p.secret, TrustedHelp.Purpose.HEALTH, s.toJson(), now, TrustedHelp.healthItemId(p.secret))
        val ref = items(m.box).document(m.id)
        val done = withTimeoutOrNull(20_000L) {
            // Items can't be changed (rules), so the old summary is deleted and the new one added.
            ref.delete().await()
            // A day inside the rules' 8-day limit: a TV clock running fast must not get every write refused.
            ref.set(mailMap(m, now + 7 * 24 * 3_600_000L)).await()
            true
        }
        if (done == true) null else false
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        quota(e)
    }

    fun publishSoon(c: Context) {
        val app = c.applicationContext
        if (TrustedHelpers.helpers(app).none { it.shareHealth } && withdrawals(app).isEmpty()) return
        scope.launch { publish(app) }
    }

    // ── the person's device: requests and suggestions from helpers ───────────

    /** Reads each helper's mail to this device, shows what's still good, and clears it. */
    /** Set when mail couldn't be read because no screen was in front; read on the next screen. */
    @Volatile var checkOnResume = false
        private set

    suspend fun checkMessages(c: Context) = inbox.withLock {
        val app = c.applicationContext
        val helpers = TrustedHelpers.helpers(app)
        if (helpers.isEmpty()) return@withLock
        // Mail is deleted once read, so it's only read when a screen can show it (or it's a car,
        // where it goes to the saved list): otherwise it stays in the mailbox for the next screen.
        val front = TrustedHelpers.frontActivity()
        if ((front == null || front.isFinishing) && !com.iptvapp.screensaver.ScreensaverGate.isCar(app)) {
            checkOnResume = true
            return@withLock
        }
        checkOnResume = false
        try { TrustedHelpers.signIn() } catch (_: Exception) { return@withLock }
        val seen = prefs(app).getStringSet("seen_msgs", emptySet()).orEmpty().toMutableSet()
        val now = System.currentTimeMillis()
        val found = mutableListOf<Pair<TrustedHelp.Pair, DeviceHealth.Message>>()
        for (p in helpers) {
            val box = TrustedHelp.box(p.secret, TrustedHelp.Purpose.TO_PERSON)
            val docs = try {
                withTimeoutOrNull(15_000L) { items(box).get(Source.SERVER).await() }?.documents.orEmpty()
            } catch (_: Exception) { emptyList() }
            for (d in docs) {
                val m = mailOf(box, d)
                val msg = TrustedHelp.openMail(p.secret, TrustedHelp.Purpose.TO_PERSON, m, now, DeviceHealth.SUGGESTION_MS)
                    ?.let { DeviceHealth.Message.fromJson(it, toPerson = true) }
                if (msg != null && d.id !in seen && m.sentAtMs >= now - DeviceHealth.lifetime(msg.kind)) found += p to msg
                seen += d.id
                try { d.reference.delete().await() } catch (_: Exception) { }
            }
        }
        prefs(app).edit().putStringSet("seen_msgs", seen.toList().takeLast(200).toSet()).apply()
        if (found.isNotEmpty()) withContext(Dispatchers.Main) { found.forEach { (p, m) -> show(app, p, m) } }
    }

    fun checkMessagesSoon(c: Context) {
        val app = c.applicationContext
        if (TrustedHelpers.helpers(app).isEmpty()) return
        scope.launch { checkMessages(app) }
    }

    /** Messages kept for later on a car device (no pop-ups while driving), newest first. */
    fun queued(c: Context): List<String> = try {
        val a = JSONArray(prefs(c).getString("queued", "[]"))
        (0 until a.length()).map { a.optString(it) }
    } catch (_: Exception) { emptyList() }

    fun clearQueued(c: Context) = prefs(c).edit().remove("queued").apply()

    private fun queue(c: Context, text: String) {
        val list = (listOf(text) + queued(c)).take(10)
        prefs(c).edit().putString("queued", JSONArray(list).toString()).apply()
    }

    /** Messages read before any MKTV screen was in front: shown when one is (main thread only). */
    private val waiting = mutableListOf<Pair<TrustedHelp.Pair, DeviceHealth.Message>>()

    /** A screen came to the front: show what was waiting for one. */
    fun showWaiting(c: Context) {
        if (waiting.isEmpty()) return
        val list = waiting.toList()
        waiting.clear()
        list.forEach { (p, m) -> show(c.applicationContext, p, m) }
    }

    private fun show(app: Context, p: TrustedHelp.Pair, m: DeviceHealth.Message) {
        val name = SupportSession.HELPER_NAME
        val a = TrustedHelpers.frontActivity()
        val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date())
        if (!com.iptvapp.screensaver.ScreensaverGate.isCar(app) && (a == null || a.isFinishing)) {
            // MKTV is opening (or between screens): keep it for the next screen. Past 10, it goes
            // to the saved messages in Family Support below rather than being lost.
            if (waiting.size < 10) { waiting += p to m; return }
        }
        if (a == null || com.iptvapp.screensaver.ScreensaverGate.isCar(a)) {
            queue(app, when (m.kind) {
                MessageKind.HELP -> "$at: $name asked to help you. Open Family Support and choose Get help from $name."
                MessageKind.TIP -> "$at: $name suggests: ${m.text}"
                else -> "$at: $name suggests updating MKTV (Settings, then Check for updates)."
            })
            return
        }
        when (m.kind) {
            MessageKind.HELP -> {
                // Already being helped: say so rather than leave the helper waiting.
                if (FamilySupport.busy) { reply(app, p, MessageKind.DECLINED, m.requestId); return }
                AlertDialog.Builder(a)
                    .setTitle("Your $name would like to help you.")
                    .setMessage("If you allow it, MKTV calls $name and they connect. You'll see who it is and can end help at any time.")
                    .setPositiveButton("Allow Help") { _, _ ->
                        reply(app, p, MessageKind.ACCEPTED, m.requestId)
                        // Only the helper who asked is called, not every trusted helper.
                        a.startActivity(Intent(a, com.iptvapp.ui.support.FamilySupportActivity::class.java)
                            .putExtra(com.iptvapp.ui.support.FamilySupportActivity.EXTRA_CALL_HELPER, p.inbox))
                    }
                    .setNegativeButton("Not Now") { _, _ -> reply(app, p, MessageKind.DECLINED, m.requestId) }
                    .show()
            }
            MessageKind.TIP -> AlertDialog.Builder(a)
                .setTitle("$name suggests")
                .setMessage(m.text)
                .setPositiveButton("OK", null)
                .show()
            MessageKind.UPDATE -> AlertDialog.Builder(a)
                .setTitle("$name suggests updating MKTV")
                .setMessage("A newer MKTV may fix what you're seeing. MKTV checks for the update; Android asks you before anything is installed.")
                .setPositiveButton("Check for update") { _, _ ->
                    Toast.makeText(a, "Checking for an update…", Toast.LENGTH_SHORT).show()
                    val s = (a as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope
                    com.iptvapp.update.UpdateChecker(a).check(s ?: kotlinx.coroutines.MainScope())
                }
                .setNegativeButton("Not Now", null)
                .show()
            else -> {}
        }
    }

    private fun reply(app: Context, p: TrustedHelp.Pair, kind: MessageKind, rid: String) {
        scope.launch { sendMail(app, p, TrustedHelp.Purpose.TO_HELPER, DeviceHealth.Message(kind, "", rid), DeviceHealth.HELP_REQUEST_MS) }
    }

    // ── the helper's phone: sending ──────────────────────────────────────────

    private suspend fun sendMail(c: Context, p: TrustedHelp.Pair, purpose: TrustedHelp.Purpose, msg: DeviceHealth.Message, lifeMs: Long): Boolean = try {
        TrustedHelpers.signIn()
        val now = System.currentTimeMillis()
        val m = TrustedHelp.sealMail(p.secret, purpose, msg.toJson(), now)
        withTimeoutOrNull(15_000L) { items(m.box).document(m.id).set(mailMap(m, now + lifeMs + 60_000L)).await(); true } ?: false
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        false
    }

    /** Asks the device's person whether you may help. True when it was sent. */
    suspend fun requestSupport(c: Context, p: TrustedHelp.Pair): Boolean {
        val rid = HandoffCrypto.randomHex(16)
        val ok = sendMail(c, p, TrustedHelp.Purpose.TO_PERSON, DeviceHealth.Message(MessageKind.HELP, "", rid), DeviceHealth.HELP_REQUEST_MS)
        if (ok) prefs(c).edit().putString("req_${p.inbox}", "$rid|${System.currentTimeMillis()}").remove("ans_${p.inbox}").apply()
        return ok
    }

    suspend fun sendTip(c: Context, p: TrustedHelp.Pair, text: String): Boolean {
        val t = SupportText.clean(text, DeviceHealth.MAX_TIP).ifBlank { return false }
        return sendMail(c, p, TrustedHelp.Purpose.TO_PERSON, DeviceHealth.Message(MessageKind.TIP, t, HandoffCrypto.randomHex(16)), DeviceHealth.SUGGESTION_MS)
    }

    suspend fun suggestUpdate(c: Context, p: TrustedHelp.Pair): Boolean =
        sendMail(c, p, TrustedHelp.Purpose.TO_PERSON, DeviceHealth.Message(MessageKind.UPDATE, "", HandoffCrypto.randomHex(16)), DeviceHealth.SUGGESTION_MS)

    /** A support request still waiting (sent in the last 15 minutes), as its send time, or 0. */
    fun outstandingRequest(c: Context, inbox: String): Long {
        val v = prefs(c).getString("req_$inbox", null) ?: return 0L
        val at = v.substringAfter('|').toLongOrNull() ?: return 0L
        return if (System.currentTimeMillis() - at < DeviceHealth.HELP_REQUEST_MS) at else 0L
    }

    /** "accepted" or "declined" for the latest request, or null with no answer yet. */
    fun requestAnswer(c: Context, inbox: String): String? = prefs(c).getString("ans_$inbox", null)

    /** Reads the answer to a waiting request. */
    suspend fun checkAnswer(c: Context, p: TrustedHelp.Pair) {
        val rid = prefs(c).getString("req_${p.inbox}", null)?.substringBefore('|') ?: return
        if (outstandingRequest(c, p.inbox) == 0L) return
        try {
            TrustedHelpers.signIn()
            val box = TrustedHelp.box(p.secret, TrustedHelp.Purpose.TO_HELPER)
            val docs = withTimeoutOrNull(15_000L) { items(box).get(Source.SERVER).await() }?.documents.orEmpty()
            val now = System.currentTimeMillis()
            for (d in docs) {
                val msg = TrustedHelp.openMail(p.secret, TrustedHelp.Purpose.TO_HELPER, mailOf(box, d), now, DeviceHealth.HELP_REQUEST_MS)
                    ?.let { DeviceHealth.Message.fromJson(it, toPerson = false) }
                if (msg != null && msg.requestId == rid) prefs(c).edit().putString("ans_${p.inbox}", msg.kind.wire).apply()
                try { d.reference.delete().await() } catch (_: Exception) { }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }

    // ── the helper's phone: reading health ───────────────────────────────────

    /** The latest accepted summary of a device, or null. */
    fun cached(c: Context, inbox: String): DeviceHealth.Summary? {
        val o = try { JSONObject(prefs(c).getString("h_$inbox", null) ?: return null) } catch (_: Exception) { return null }
        return DeviceHealth.Summary.fromJson(o.optString("j"), o.optLong("at"))
    }

    /** When Device Center last read Firestore, and whether that worked. */
    fun lastRefresh(c: Context): Long = prefs(c).getLong("lastPoll", 0L)
    fun refreshProblem(c: Context): String? = prefs(c).getString("pollError", null)

    /**
     * Reads each helped device's summary. A summary is accepted only if it opens with that
     * pairing's health key, is under 8 days old and isn't older than one already accepted (no
     * replay). A missing summary clears the cache (sharing withdrawn or device removed).
     */
    suspend fun refresh(c: Context, minGapMs: Long): Boolean = reading.withLock {
        val app = c.applicationContext
        val pr = prefs(app)
        val now = System.currentTimeMillis()
        if (now < pr.getLong("backoff", 0L)) return@withLock false
        if (now - pr.getLong("lastPoll", 0L) < minGapMs) return@withLock false
        val pairs = TrustedHelpers.helped(app)
        if (pairs.isEmpty()) return@withLock false
        try { TrustedHelpers.signIn() } catch (_: Exception) {
            pr.edit().putString("pollError", "No connection").apply(); return@withLock false
        }
        var error: String? = null
        for (p in pairs) {
            val box = TrustedHelp.box(p.secret, TrustedHelp.Purpose.HEALTH)
            val d = try {
                withTimeoutOrNull(15_000L) { items(box).document(TrustedHelp.healthItemId(p.secret)).get(Source.SERVER).await() }
                    ?: run { error = "No connection"; null }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (quota(e)) {
                    pr.edit().putLong("backoff", now + QUOTA_BACKOFF_MS).putString("pollError", "The service is busy. Showing saved reports.").apply()
                    return@withLock false
                }
                error = "No connection"
                null
            } ?: continue
            // Missing: withdrawn, or caught between the device's delete and its new summary. Only a
            // second miss in a row (reads are minutes apart) clears it; the replay watermark stays.
            if (!d.exists()) {
                val misses = pr.getInt("hm_${p.inbox}", 0) + 1
                pr.edit().putInt("hm_${p.inbox}", misses).apply { if (misses >= 2) remove("h_${p.inbox}") }.apply()
                continue
            }
            pr.edit().remove("hm_${p.inbox}").apply()
            val m = mailOf(box, d)
            val body = TrustedHelp.openMail(p.secret, TrustedHelp.Purpose.HEALTH, m, now, DeviceHealth.MAX_AGE_MS) ?: continue
            if (m.sentAtMs < pr.getLong("ha_${p.inbox}", 0L)) continue
            val s = DeviceHealth.Summary.fromJson(body, m.sentAtMs) ?: continue
            pr.edit().putString("h_${p.inbox}", JSONObject().put("j", body).put("at", m.sentAtMs).toString())
                .putLong("ha_${p.inbox}", m.sentAtMs).apply()
            TrustedHelpers.update(app, p.secret) {
                it.copy(model = s.model.ifEmpty { it.model }, deviceType = s.deviceType.ifEmpty { it.deviceType },
                    versionCode = if (s.versionCode > 0) s.versionCode else it.versionCode)
            }
        }
        pr.edit().putLong("lastPoll", now).apply {
            if (error == null) remove("pollError") else putString("pollError", "Some devices couldn't be checked: $error. Showing saved reports.")
        }.apply()
        true
    }

    /** Latest MKTV release, from the same release metadata the update check reads (cached 6 h). */
    suspend fun latestVersion(c: Context): Pair<Int, String> {
        val pr = prefs(c)
        val cachedCode = pr.getInt("latestCode", 0)
        if (cachedCode > 0 && System.currentTimeMillis() - pr.getLong("latestAt", 0L) < 6 * 3_600_000L) {
            return cachedCode to pr.getString("latestName", "").orEmpty()
        }
        return withContext(Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
                val body = client.newCall(okhttp3.Request.Builder().url(VERSION_URL).header("Cache-Control", "no-cache").build())
                    .execute().use { if (it.isSuccessful) it.body?.string() else null }
                val j = JSONObject(body ?: return@withContext cachedCode to pr.getString("latestName", "").orEmpty())
                val code = j.optInt("versionCode")
                val name = j.optString("versionName")
                if (code > 0) pr.edit().putInt("latestCode", code).putString("latestName", name).putLong("latestAt", System.currentTimeMillis()).apply()
                code to name
            } catch (_: Exception) {
                cachedCode to pr.getString("latestName", "").orEmpty()
            }
        }.let { if (it.first > 0) it else maxOf(cachedCode, BuildConfig.VERSION_CODE) to it.second.ifEmpty { BuildConfig.VERSION_NAME } }
    }

    fun cachedLatestName(c: Context): String = prefs(c).getString("latestName", "").orEmpty()

    fun cachedLatest(c: Context): Int = maxOf(prefs(c).getInt("latestCode", 0), BuildConfig.VERSION_CODE)

    // ── help requests waiting, and sessions ──────────────────────────────────

    fun markPending(c: Context, inbox: String, atMs: Long) = prefs(c).edit().putLong("pend_$inbox", atMs).apply()
    fun clearPending(c: Context, inbox: String) = prefs(c).edit().remove("pend_$inbox").apply()

    /** When this device last asked for help and nobody has connected yet (kept two hours), or 0. */
    fun pending(c: Context, inbox: String): Long {
        val at = prefs(c).getLong("pend_$inbox", 0L)
        return if (at > 0L && System.currentTimeMillis() - at < 2 * 3_600_000L) at else 0L
    }

    fun forgetDevice(c: Context, inbox: String) {
        val e = prefs(c).edit()
        listOf("h_", "ha_", "hm_", "al_", "pend_", "req_", "ans_").forEach { e.remove(it + inbox) }
        e.apply()
    }

    fun rows(c: Context): List<DeviceHealth.Row> {
        val now = System.currentTimeMillis()
        val latest = cachedLatest(c)
        val inSession = FamilySupport.sessionInbox.takeIf { FamilySupport.busy }
        return TrustedHelpers.helped(c).map { p ->
            DeviceHealth.Row(p, DeviceHealth.assess(cached(c, p.inbox), now, latest, p.versionCode), pending(c, p.inbox), p.inbox == inSession)
        }
    }

    // ── alerts ───────────────────────────────────────────────────────────────

    fun alertPrefs(c: Context) = DeviceHealth.AlertPrefs.fromJson(prefs(c).getString("alertPrefs", null))
    fun setAlertPrefs(c: Context, p: DeviceHealth.AlertPrefs) = prefs(c).edit().putString("alertPrefs", p.toJson()).apply()
    fun helpAlerts(c: Context) = prefs(c).getBoolean("helpAlerts", true)
    fun setHelpAlerts(c: Context, on: Boolean) = prefs(c).edit().putBoolean("helpAlerts", on).apply()

    /** From the 15-minute check: reads health at most every 2 hours and tells new problems once. */
    suspend fun pollAlerts(c: Context) {
        val app = c.applicationContext
        if (TrustedHelpers.helped(app).isEmpty()) return
        // Reads Firestore at most every 2 hours; the alerts below are judged from the saved reports
        // every time (a Device Center refresh counts too), and each problem is still told once.
        if (refresh(app, POLL_MS)) latestVersion(app)
        val choices = alertPrefs(app)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        for (r in rows(app)) {
            val key = "al_${r.pair.inbox}"
            val prev = prefs(app).getStringSet(key, emptySet()).orEmpty()
            val (tell, keep) = DeviceHealth.alerts(prev, r.a, choices, hour)
            if (tell.isNotEmpty() && notifyHealth(app, r.pair, tell)) prefs(app).edit().putStringSet(key, keep).apply()
            else if (tell.isEmpty() && keep != prev) prefs(app).edit().putStringSet(key, keep).apply()
        }
    }

    private fun notifyHealth(c: Context, p: TrustedHelp.Pair, problems: List<DeviceHealth.Problem>): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val sys = c.getSystemService(NotificationManager::class.java)
            if (sys.getNotificationChannel(CHANNEL_HEALTH) == null) {
                sys.createNotificationChannel(NotificationChannel(CHANNEL_HEALTH, "Device health alerts", NotificationManager.IMPORTANCE_DEFAULT))
            }
            if (sys.getNotificationChannel(CHANNEL_HEALTH)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        val open = PendingIntent.getActivity(c, p.inbox.hashCode(),
            Intent(c, com.iptvapp.ui.support.DeviceCenterActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_DEVICE, p.inbox),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL_HEALTH)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("${p.label}: ${problems.first().kind.label}")
            .setContentText(problems.joinToString(". ") { it.text })
            .setStyle(NotificationCompat.BigTextStyle().bigText(problems.joinToString("\n") { it.text }))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        return try { NotificationManagerCompat.from(c).notify("device_health", p.inbox.hashCode(), n); true } catch (_: SecurityException) { false }
    }

    // ── support history (local) ──────────────────────────────────────────────

    fun history(c: Context) = DeviceHealth.historyFromJson(prefs(c).getString("history", null))
    private fun saveHistory(c: Context, list: List<DeviceHealth.HistoryEntry>) =
        prefs(c).edit().putString("history", DeviceHealth.historyToJson(list)).apply()

    fun deleteHistory(c: Context, id: String) = saveHistory(c, history(c).filter { it.id != id })
    fun clearHistory(c: Context) = prefs(c).edit().remove("history").apply()
    fun setNote(c: Context, id: String, note: String) =
        saveHistory(c, history(c).map { if (it.id == id) it.copy(note = SupportText.clean(note, 300)) else it })

    /** The helper's session ended: keep a line about it (words only). */
    fun recordSession(c: Context, s: SupportSession, reason: EndReason, inbox: String?) {
        val pair = inbox?.let { i -> TrustedHelpers.helped(c).firstOrNull { it.inbox == i } }
        val report = s.report.value
        val device = pair?.label ?: report?.device?.takeIf { it.isNotBlank() } ?: "Their device"
        val actions = s.log.value.filter { it.ok == true }.map { SupportText.clean(it.text, 80) }.distinct().take(8)
        val outcome = SupportText.clean(reason.message, 80)
        saveHistory(c, DeviceHealth.addHistory(history(c), DeviceHealth.HistoryEntry(
            HandoffCrypto.randomHex(8), device, System.currentTimeMillis(), DeviceHealth.category(report, System.currentTimeMillis()),
            actions, outcome, inbox = pair?.inbox.orEmpty())))
    }
}

/** The person's device: sends its health summary to the helpers it shares with, every 12 hours or so. */
class HealthShareWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TrustedDevices.publish(applicationContext)
        // A report still to withdraw is retried by WorkManager too, not only by the next run.
        return if (TrustedDevices.withdrawalsPending(applicationContext)) Result.retry() else Result.success()
    }
}
