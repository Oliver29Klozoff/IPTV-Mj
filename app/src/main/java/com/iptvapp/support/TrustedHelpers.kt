package com.iptvapp.support

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Trusted helpers on Android: the pairings this device keeps, calling a helper, and (on the
 * helper's phone) watching for calls without any server. While MKTV is open, and while the
 * "listen for help requests" service runs, a Firestore listener hears a call within a second or
 * two; a 15-minute WorkManager check catches anything missed while both were stopped.
 */
object TrustedHelpers {
    private const val PREFS = "support_trusted"
    private const val KEY_PAIRS = "pairs"
    /**
     * Continuous listening, opt-in since v8.50. The v8.47 key ("listen", on by default) is no longer
     * read, so an upgraded phone stops the listener and its notification unless this is turned on.
     */
    private const val KEY_LISTEN = "listen_always"
    private const val KEY_SEEN = "seen"
    const val CHANNEL_CALLS = "support_calls"
    const val CHANNEL_LISTEN = "support_listen"
    const val EXTRA_JOIN_CODE = "support_join_code"
    const val EXTRA_JOIN_DEVICE = "support_join_device"
    const val EXTRA_JOIN_INBOX = "support_join_inbox"
    private const val COLLECTION = "support_rings"
    private const val RINGS = "r"
    private const val WORK = "support_ring_check"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checking = Mutex()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pairs(c: Context): List<TrustedHelp.Pair> = TrustedHelp.fromJson(prefs(c).getString(KEY_PAIRS, null))
    fun helpers(c: Context) = pairs(c).filter { !it.helper }
    fun helped(c: Context) = pairs(c).filter { it.helper }

    fun save(c: Context, p: TrustedHelp.Pair) {
        prefs(c).edit().putString(KEY_PAIRS, TrustedHelp.toJson(TrustedHelp.add(pairs(c), p))).apply()
        if (p.helper) startWatching(c)
        relisten(c)
    }

    fun remove(c: Context, secret: String) {
        // The pairing goes first, so nothing can still send to it while its report is withdrawn.
        val gone = pairs(c).firstOrNull { it.secret == secret }
        prefs(c).edit().putString(KEY_PAIRS, TrustedHelp.toJson(pairs(c).filter { it.secret != secret })).apply()
        gone?.let { p -> if (p.helper) TrustedDevices.forgetDevice(c, p.inbox) else TrustedDevices.forgetHelper(c, p) }
        if (helped(c).isEmpty()) stopWatching(c) else startWatching(c)
        relisten(c)
    }


    /** The open-app listeners again, after the list of helped devices changed. */
    private fun relisten(c: Context) {
        val app = c.applicationContext
        openRegs.forEach { it.remove() }
        openRegs = if (started > 0) listen(app) { checkSoon(app) } else emptyList()
        personRegs.forEach { it.remove() }
        personRegs = if (started > 0) listenPerson(app) else emptyList()
    }

    fun rename(c: Context, secret: String, label: String) {
        val clean = SupportText.clean(label, 40).ifEmpty { return }
        update(c, secret) { it.copy(label = clean) }
    }

    /** Changes one saved pairing (Device Center: name, group, favorite, last seen model and version). */
    @Synchronized
    fun update(c: Context, secret: String, change: (TrustedHelp.Pair) -> TrustedHelp.Pair) {
        val list = pairs(c)
        if (list.none { it.secret == secret }) return
        prefs(c).edit().putString(KEY_PAIRS, TrustedHelp.toJson(list.map { if (it.secret == secret) change(it).copy(secret = secret, helper = it.helper) else it })).apply()
    }

    /**
     * Helper's phone: keep listening while MKTV is closed. Off by default: Android requires a
     * notification for as long as it runs. Off, requests are heard while MKTV is open and by the
     * quiet check about every 15 minutes.
     */
    fun listening(c: Context): Boolean = prefs(c).getBoolean(KEY_LISTEN, false)

    fun setListening(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_LISTEN, on).apply()
        startWatching(c)
    }

    // ── calling (the person's device) ────────────────────────────────────────

    internal suspend fun signIn() = signedIn()

    private suspend fun signedIn() {
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser == null) auth.signInAnonymously().await()
    }

    private fun rings(inbox: String) = FirebaseFirestore.getInstance().collection(COLLECTION).document(inbox).collection(RINGS)

    /** Leaves [code] for every trusted helper, or only the one with [onlyInbox]. True when at least one call went out. */
    suspend fun call(c: Context, code: String, onlyInbox: String? = null): Boolean {
        val helpers = helpers(c).filter { onlyInbox == null || it.inbox == onlyInbox }
        if (helpers.isEmpty()) return false
        val device = Build.MODEL.orEmpty().ifEmpty { "MKTV" }
        var sent = false
        try {
            signedIn()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return false
        }
        // Each helper on its own: one that can't be reached doesn't stop the others.
        for (p in helpers) {
            val ok = try {
                val now = System.currentTimeMillis()
                val r = TrustedHelp.seal(p.secret, code, device, now)
                withTimeoutOrNull(15_000L) {
                    rings(p.inbox).document(r.id).set(mapOf(
                        "n" to r.nonceHex, "c" to r.cipherHex, "at" to r.sentAtMs,
                        "exp" to Timestamp(Date(now + SupportSession.CODE_MS)),
                    )).await()
                    true
                } ?: false
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false
            }
            sent = sent || ok
        }
        return sent
    }

    // ── watching (the helper's phone) ────────────────────────────────────────

    private var started = 0
    private var openRegs: List<ListenerRegistration> = emptyList()
    private var personRegs: List<ListenerRegistration> = emptyList()
    private var restarted = false
    private var front: java.lang.ref.WeakReference<Activity>? = null
    /** While MKTV is open on a sharing device: a local check every 30 minutes (sends only on a significant change). */
    private var healthJob: kotlinx.coroutines.Job? = null

    /** The MKTV screen in front, for Device Center pop-ups on the person's device. */
    fun frontActivity(): Activity? = front?.get()

    /** While any MKTV screen is showing, listen for calls (and start the background parts once). */
    fun install(app: android.app.Application) {
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (started++ > 0) return
                // The person's device: requests from its helpers, and a health summary when due.
                if (helpers(app).isNotEmpty()) {
                    personRegs = listenPerson(app)
                    TrustedDevices.checkMessagesSoon(app)
                    TrustedDevices.publishSoon(app)
                    TrustedDevices.scheduleSharing(app)
                    healthJob?.cancel()
                    healthJob = scope.launch {
                        while (true) {
                            kotlinx.coroutines.delay(TrustedDevices.PUBLISH_CHANGED_MS)
                            TrustedDevices.publish(app)
                        }
                    }
                }
                if (helped(app).isEmpty()) return
                if (!restarted) { restarted = true; startWatching(app) }
                openRegs = listen(app) { checkSoon(app) }
                checkSoon(app)
            }
            override fun onActivityStopped(activity: Activity) {
                if (started > 0 && --started == 0) {
                    openRegs.forEach { it.remove() }; openRegs = emptyList()
                    personRegs.forEach { it.remove() }; personRegs = emptyList()
                    healthJob?.cancel(); healthJob = null
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityResumed(activity: Activity) {
                front = java.lang.ref.WeakReference(activity)
                TrustedDevices.showWaiting(activity)
                if (TrustedDevices.checkOnResume) TrustedDevices.checkMessagesSoon(activity)
            }
            override fun onActivityPaused(activity: Activity) { if (front?.get() === activity) front = null }
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** Starts what's wanted: the listener service (if on) and the backstop check (if any devices). */
    fun startWatching(c: Context) {
        val app = c.applicationContext
        if (helped(app).isEmpty()) { stopWatching(app); return }
        try {
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RingCheckWorker>(15, TimeUnit.MINUTES).build())
        } catch (_: IllegalStateException) {
            // WorkManager not set up (only in tests): the listener still works.
        }
        if (listening(app)) {
            try {
                androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, HelpListenService::class.java))
            } catch (_: Exception) {
                // Not allowed from the background right now; the backstop check still runs.
            }
        } else {
            app.stopService(Intent(app, HelpListenService::class.java))
        }
    }

    fun stopWatching(c: Context) {
        val app = c.applicationContext
        try { WorkManager.getInstance(app).cancelUniqueWork(WORK) } catch (_: IllegalStateException) { }
        app.stopService(Intent(app, HelpListenService::class.java))
    }

    /** The person's device, while MKTV is open: hears its helpers' requests and suggestions. */
    private fun listenPerson(c: Context): List<ListenerRegistration> {
        val app = c.applicationContext
        scope.launch { try { signedIn() } catch (_: Exception) { } }
        return helpers(app).map { p ->
            FirebaseFirestore.getInstance().collection("mailboxes").document(TrustedHelp.box(p.secret, TrustedHelp.Purpose.TO_PERSON))
                .collection("items").addSnapshotListener { snap, error ->
                    if (error == null && snap != null && !snap.isEmpty) TrustedDevices.checkMessagesSoon(app)
                }
        }
    }

    /** Listens to every helped device's mailbox; [onChange] runs on each new call. */
    internal fun listen(c: Context, onChange: () -> Unit): List<ListenerRegistration> {
        scope.launch { try { signedIn() } catch (_: Exception) { } }
        return helped(c).map { p ->
            rings(p.inbox).addSnapshotListener { snap, error ->
                if (error == null && snap != null && !snap.isEmpty) onChange()
            }
        }
    }

    /** Reads every helped device's mailbox, shows a notification for each new call, and clears them. */
    suspend fun check(c: Context) = checking.withLock {
        val app = c.applicationContext
        val pairs = helped(app)
        if (pairs.isEmpty()) return@withLock
        try { signedIn() } catch (_: Exception) { return@withLock }
        // Without notification permission nothing can be shown: leave the calls where they are,
        // except one you asked for from an open Device Center, which connects without a notification.
        val showable = canNotify(app)
        val centerOpen = frontActivity() is com.iptvapp.ui.support.DeviceCenterActivity
        if (!showable && !centerOpen) return@withLock
        val seen = prefs(app).getStringSet(KEY_SEEN, emptySet()).orEmpty().toMutableSet()
        for (p in pairs) {
            if (!showable && TrustedDevices.outstandingRequest(app, p.inbox) == 0L) continue
            val docs = try {
                withTimeoutOrNull(15_000L) { rings(p.inbox).get(Source.SERVER).await() }?.documents.orEmpty()
            } catch (_: Exception) { emptyList() }
            // A device has one help session at a time, so a newer call replaces an older one (its
            // code is gone): only the newest is shown. One too old to join shows as missed.
            var newest: TrustedHelp.Call? = null
            val now = System.currentTimeMillis()
            for (d in docs) {
                val ring = TrustedHelp.Ring(d.id, d.getString("n") ?: "", d.getString("c") ?: "", d.getLong("at") ?: 0L)
                val call = TrustedHelp.open(p.secret, ring, now, TrustedHelp.MISSED_MAX_AGE_MS)
                if (call != null && d.id !in seen && (newest == null || call.sentAtMs > newest.sentAtMs)) newest = call
                seen += d.id
                try { d.reference.delete().await() } catch (_: Exception) { }
            }
            newest?.let { if (it.live(now)) notifyCall(app, p, it) else notifyMissed(app, p, it) }
        }
        prefs(app).edit().putStringSet(KEY_SEEN, seen.toList().takeLast(200).toSet()).apply()
    }

    /** Ring check plus, at most every two hours, the Device Center health alerts. */
    suspend fun checkAll(c: Context) {
        check(c)
        try { TrustedDevices.pollAlerts(c) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
    }

    fun checkSoon(c: Context) {
        val app = c.applicationContext
        scope.launch { checkAll(app) }
    }

    /** Whether a help request notification would actually show (permission, app and channel on). */
    private fun canNotify(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            callsChannel(c)
            val ch = c.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_CALLS)
            if (ch == null || ch.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    private fun callsChannel(c: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val sys = c.getSystemService(NotificationManager::class.java)
            if (sys.getNotificationChannel(CHANNEL_CALLS) == null) {
                sys.createNotificationChannel(NotificationChannel(CHANNEL_CALLS, "Family help requests", NotificationManager.IMPORTANCE_HIGH))
            }
        }
    }

    /** A call found too late to join (the backstop check, or a phone that was off). */
    private fun notifyMissed(c: Context, p: TrustedHelp.Pair, call: TrustedHelp.Call) {
        callsChannel(c)
        // Too late to join: not shown as a waiting request in Device Center, only this notice.
        if (!TrustedDevices.helpAlerts(c)) return
        // Opens that device in Device Center, where Request Support Session asks them to connect again.
        val open = PendingIntent.getActivity(c, p.secret.hashCode() xor 1, Intent(c, com.iptvapp.ui.support.DeviceCenterActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(TrustedDevices.EXTRA_DEVICE, p.inbox), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(call.sentAtMs))
        val n = NotificationCompat.Builder(c, CHANNEL_CALLS)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("Missed help request from ${p.label}")
            .setContentText("They asked for help at $at. Tap to ask them to connect again.")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try { NotificationManagerCompat.from(c).notify("support_call", p.secret.hashCode(), n) } catch (_: SecurityException) { }
    }

    private fun notifyCall(c: Context, p: TrustedHelp.Pair, call: TrustedHelp.Call) {
        val nm = NotificationManagerCompat.from(c)
        callsChannel(c)
        TrustedDevices.markPending(c, p.inbox, call.sentAtMs)
        val open = Intent(c, com.iptvapp.ui.support.FamilySupportActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_JOIN_CODE, call.code)
            .putExtra(EXTRA_JOIN_DEVICE, p.label)
            .putExtra(EXTRA_JOIN_INBOX, p.inbox)
        // You asked to help this device from Device Center and it's still in front: connect now.
        val a = frontActivity()
        if (a is com.iptvapp.ui.support.DeviceCenterActivity && !a.isFinishing && TrustedDevices.outstandingRequest(c, p.inbox) > 0L) {
            a.runOnUiThread { a.startActivity(open) }
            return
        }
        if (!TrustedDevices.helpAlerts(c)) return
        val tap = PendingIntent.getActivity(c, p.secret.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val left = SupportSession.CODE_MS - (System.currentTimeMillis() - call.sentAtMs)
        val n = NotificationCompat.Builder(c, CHANNEL_CALLS)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("${p.label} needs help")
            .setContentText("Tap to connect to their MKTV.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(left.coerceAtLeast(10_000L))
            .setContentIntent(tap)
            .build()
        try { nm.notify("support_call", p.secret.hashCode(), n) } catch (_: SecurityException) { }
    }

    /** The helper's notification permission (Android 13+), asked once a device is saved. */
    fun askForNotifications(a: Activity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4701)
        }
    }
}

/** The helper's phone: keeps a listener on the helped devices' mailboxes while it runs. */
class HelpListenService : Service() {
    private var regs: List<ListenerRegistration> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Restarted by Android (no intent: the v8.47 sticky listener after an update) while it's
        // off: stop without ever showing the notification. Only startForegroundService needs one.
        if (intent == null && (TrustedHelpers.helped(this).isEmpty() || !TrustedHelpers.listening(this))) {
            stopSelf(); return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) {
            val sys = getSystemService(NotificationManager::class.java)
            if (sys.getNotificationChannel(TrustedHelpers.CHANNEL_LISTEN) == null) {
                sys.createNotificationChannel(NotificationChannel(TrustedHelpers.CHANNEL_LISTEN, "Listening for help requests", NotificationManager.IMPORTANCE_MIN))
            }
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, com.iptvapp.ui.support.FamilySupportActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, TrustedHelpers.CHANNEL_LISTEN)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("Listening for help requests")
            .setContentText("Family members can call you from MKTV. Turn this off in Family Support.")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(4702, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            else startForeground(4702, n)
        } catch (_: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        // Any start (a queued one after the helper turned instant alerts off included) stops here when off.
        // It must come after startForeground: a startForegroundService that never calls it crashes MKTV on
        // Android 12+. The notification is then removed with the service at once.
        if (TrustedHelpers.helped(this).isEmpty() || !TrustedHelpers.listening(this)) { stopSelf(); return START_NOT_STICKY }
        regs.forEach { it.remove() }
        regs = TrustedHelpers.listen(this) { TrustedHelpers.checkSoon(this) }
        TrustedHelpers.checkSoon(this)
        return START_STICKY
    }

    override fun onDestroy() {
        regs.forEach { it.remove() }
        regs = emptyList()
        super.onDestroy()
    }
}

/** The backstop: checks for calls every 15 minutes or so, even when the listener isn't running. */
class RingCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TrustedHelpers.checkAll(applicationContext)
        return Result.success()
    }
}

/** Starts listening again after the phone restarts or MKTV updates. */
class HelpListenBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            TrustedHelpers.startWatching(context)
        }
    }
}
