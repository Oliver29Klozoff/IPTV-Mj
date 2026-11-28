package com.iptvapp.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener

/**
 * Keeps the phone awake while it relays a cast. When MKTV casts through [IptvCastProxy] the
 * Chromecast fetches every segment from this phone, so a locked screen, MKTV in the background or
 * Wi-Fi power saving starved the receiver: the picture froze, then jumped back to a segment it
 * still had. While a relayed cast runs this holds the CPU and Wi-Fi awake and shows a "Casting"
 * notification (which also keeps the process from being killed). It stops itself when the cast
 * session ends, even if the player screen isn't there to notice.
 */
class CastRelayService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private var watchedClient: com.google.android.gms.cast.framework.media.RemoteMediaClient? = null

    // Connected but not playing (load failed, movie ended, paused a long time): let the phone
    // sleep. The service and its watch stay, so playing again (Play on the receiver or the Cast
    // controls, which never pass through the player screen) takes the locks back.
    private val idleStop = Runnable { releaseLocks() }

    private val mediaCallback = object : com.google.android.gms.cast.framework.media.RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val status = watchedClient?.mediaStatus
            val delay = idleStopDelayMs(status?.playerState, status?.idleReason)
            handler.removeCallbacks(idleStop)
            if (delay != null) handler.postDelayed(idleStop, delay)
            else if (status?.playerState in RELAYING_STATES) holdLocks()
        }
    }

    // The wake lock is taken with a timeout (never held forever if something goes wrong) and
    // renewed on this beat for as long as the cast lasts.
    private val renew = object : Runnable {
        override fun run() {
            holdCpu()
            handler.postDelayed(this, RENEW_MS)
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionEnded(session: CastSession, error: Int) = stopSelf()
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStarted(session: CastSession, sessionId: String) {}
        override fun onSessionStartFailed(session: CastSession, error: Int) = stopSelf()
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) = stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_CASTING) {
            // The notification's Stop: ends the cast; the player screen resumes on the phone.
            try { CastContext.getSharedInstance(this).sessionManager.endCurrentSession(true) } catch (_: Exception) {}
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_IDLE) {
            releaseLocks()
            // Not running a relay (this idle call is what started it): nothing to watch.
            if (!listening) stopSelf()
            return START_NOT_STICKY
        }
        val text = notificationText(intent?.getStringExtra(EXTRA_TITLE), intent?.getStringExtra(EXTRA_DEVICE))
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, buildNotification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification(text))
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not start in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        holdLocks()
        if (!listening) {
            try {
                val manager = CastContext.getSharedInstance(this).sessionManager
                manager.addSessionManagerListener(sessionListener, CastSession::class.java)
                listening = true
                // Ended between the player asking and this starting: nothing to keep awake.
                val session = manager.currentCastSession
                if (session == null) stopSelf()
                session?.remoteMediaClient?.let { client ->
                    client.registerCallback(mediaCallback)
                    watchedClient = client
                }
            } catch (_: Exception) {}
        }
        // Not restarted by the system: a restarted service would have no cast to relay.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleStop)
        releaseLocks()
        watchedClient?.unregisterCallback(mediaCallback)
        watchedClient = null
        if (listening) {
            try {
                CastContext.getSharedInstance(this).sessionManager
                    .removeSessionManagerListener(sessionListener, CastSession::class.java)
            } catch (_: Exception) {}
            listening = false
        }
        super.onDestroy()
    }

    private var holding = false

    private fun holdLocks() {
        if (holding) return
        holding = true
        holdWifi()
        handler.removeCallbacks(renew)
        renew.run()
    }

    private fun releaseLocks() {
        holding = false
        handler.removeCallbacks(renew)
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLocks.forEach { if (it.isHeld) it.release() }
        wifiLocks.clear()
    }

    private fun holdCpu() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MKTV:castRelay")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(RENEW_MS + 5 * 60_000L)
    }

    @Suppress("DEPRECATION")
    private fun holdWifi() {
        if (wifiLocks.isNotEmpty()) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        // High-perf keeps Wi-Fi out of power save with the screen off on the phones that still
        // honour it; low-latency (Android 10+) does the same while MKTV is on screen.
        val modes = buildList {
            add(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
        }
        for (mode in modes) {
            try {
                wifi.createWifiLock(mode, "MKTV:castRelay$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                    wifiLocks += this
                }
            } catch (e: Exception) {
                Log.w(TAG, "wifi lock $mode refused", e)
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Casting", NotificationManager.IMPORTANCE_LOW))
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        // Tapping brings MKTV's existing task (the player) back to the front.
        val open = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }?.let { PendingIntent.getActivity(this, 0, it, flags) }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CastRelayService::class.java).setAction(ACTION_STOP_CASTING), flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
            .setContentTitle("Casting")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setContentIntent(open)
            .addAction(0, "Stop casting", stop)
            .build()
    }

    companion object {
        private const val TAG = "CastRelay"
        private const val CHANNEL_ID = "cast_relay"
        private const val NOTIFICATION_ID = 4711
        private const val RENEW_MS = 30 * 60_000L
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DEVICE = "device"
        private const val ACTION_STOP_CASTING = "com.iptvapp.cast.STOP_CASTING"
        private const val ACTION_IDLE = "com.iptvapp.cast.RELAY_IDLE"

        private const val IDLE_STOP_MS = 60_000L
        private val RELAYING_STATES = setOf(
            com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PLAYING,
            com.google.android.gms.cast.MediaStatus.PLAYER_STATE_BUFFERING,
            com.google.android.gms.cast.MediaStatus.PLAYER_STATE_LOADING,
        )
        private const val PAUSED_STOP_MS = 30 * 60_000L

        /**
         * How long the phone stays awake for this receiver state before letting go, or null to keep
         * it awake. Finished, failed or cancelled media stops after a minute; INTERRUPTED is a new
         * load (a channel change) and LOADING/BUFFERING/PLAYING are a cast in progress.
         */
        fun idleStopDelayMs(playerState: Int?, idleReason: Int?): Long? = when (playerState) {
            com.google.android.gms.cast.MediaStatus.PLAYER_STATE_IDLE -> when (idleReason) {
                com.google.android.gms.cast.MediaStatus.IDLE_REASON_FINISHED,
                com.google.android.gms.cast.MediaStatus.IDLE_REASON_ERROR,
                com.google.android.gms.cast.MediaStatus.IDLE_REASON_CANCELED -> IDLE_STOP_MS
                else -> null
            }
            com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PAUSED -> PAUSED_STOP_MS
            else -> null
        }

        /** "Fox News to Living Room TV". Either part may be missing. */
        fun notificationText(title: String?, device: String?): String {
            val what = title?.trim().orEmpty().ifEmpty { "MKTV" }
            val where = device?.trim().orEmpty()
            return if (where.isEmpty()) "$what · keep this phone on the same Wi-Fi" else "$what to $where"
        }

        /** Called once the phone is relaying a cast; safe to call again for a new channel. */
        fun start(context: Context, title: String?, device: String?) {
            val intent = Intent(context, CastRelayService::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_DEVICE, device)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Android 12+ refuses a foreground start from the background; the cast still runs,
                // just without the keep-awake.
                Log.w(TAG, "keep-awake not started", e)
            }
        }

        /** The cast failed to start: let the phone sleep, but keep watching in case it plays late. */
        fun idle(context: Context) {
            try {
                context.startService(Intent(context, CastRelayService::class.java).setAction(ACTION_IDLE))
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CastRelayService::class.java))
        }
    }
}
