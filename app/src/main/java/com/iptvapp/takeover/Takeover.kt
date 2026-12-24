package com.iptvapp.takeover

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.iptvapp.IptvApplication
import com.iptvapp.handoff.Handoff
import com.iptvapp.service.AudioOnlyService
import com.iptvapp.support.SupportPlayer
import com.iptvapp.ui.player.StreamSlot
import com.iptvapp.ui.takeover.TakeoverAskActivity
import com.iptvapp.ui.takeover.WatchingElsewhereActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Your provider is in use on Living Room TV. Watch here instead": most accounts allow one stream,
 * and MKTVs with the same login can settle by themselves who has it. While something plays here,
 * this device listens for the others ([changed]); refused a stream, it finds out who has it
 * ([look]) and asks for it ([take]). See TakeoverProtocol for what they say to each other.
 */
@SuppressLint("StaticFieldLeak") // The application.
object Takeover {
    /** Nobody answering on the device that is asked for this long means nobody minds. */
    const val COUNTDOWN_MS = 10_000L
    private const val LISTEN_AFTER_MS = 3_000L
    /** Between two channels, or on the way to another screen, the login is still in use here. */
    private const val LISTEN_ON_MS = 30_000L

    /** Someone else wants the login used here; [endsAtMs] on this device's uptime clock. */
    class Ask(val name: String, val endsAtMs: Long) {
        internal val stay = CompletableDeferred<Boolean>()
        /** Keep watching here ([stay]), or let the other device have it now. */
        fun answer(stay: Boolean) { this.stay.complete(stay) }
    }

    private val _ask = MutableStateFlow<Ask?>(null)
    val ask: StateFlow<Ask?> = _ask

    private var app: Context? = null
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var changing: Job? = null
    @Volatile private var store: TakeoverStore = FirestoreTakeoverStore()
    private var holder: TakeoverHolder? = null

    /** From IptvApplication.onCreate. Does nothing until something plays. */
    fun init(context: Context) {
        app = context.applicationContext
        StreamSlot.onPlaying = ::changed
    }

    private fun me(c: Context) = Me(Handoff.deviceId(c), Handoff.selfName(c))

    // ── The device that has the login ───────────────────────────────────────

    /** A stream started or ended here, or a recording did. Any thread. */
    fun changed() {
        val c = app ?: return
        main.launch {
            changing?.cancel()
            changing = main.launch {
                delay(if (StreamSlot.playing().isNotEmpty()) LISTEN_AFTER_MS else LISTEN_ON_MS)
                runCatchingCancellable { listen(c) }
            }
        }
    }

    private suspend fun listen(c: Context) {
        val playing = addresses()
        val used = withContext(Dispatchers.IO) {
            val recording = Handoff.deps(c).database().recordingDao().recordingServerIndexesNow()
            if (playing.isEmpty() && recording.isEmpty()) emptyList()
            else Handoff.deps(c).repository().streamLogins().filter { login -> login.serverIndex in recording || playing.any(login::plays) }
                .onEach { it.secret }
        }
        holder(c).serve(used)
    }

    private fun holder(c: Context) = holder ?: TakeoverHolder(
        store, background, { me(c) }, { holding(c, it) }, { mayStop(c, it) }, { login, name -> stop(c, login, name) }, SystemClock::elapsedRealtime,
    ).also { holder = it }

    /** What plays here now. The rewind buffer plays from this device, so the player says what it reads. Main thread. */
    private fun addresses(): List<String> {
        val players = StreamSlot.playing()
        if (players.isEmpty()) return emptyList()
        return players.mapNotNull(::address) + listOfNotNull(SupportPlayer.control()?.streamAddress())
    }

    private fun address(p: androidx.media3.common.Player): String? = p.currentMediaItem?.localConfiguration?.uri?.toString()

    private suspend fun plays(login: StreamLogin) = withContext(Dispatchers.Main) { addresses().any(login::plays) }

    private suspend fun holding(c: Context, login: StreamLogin): Holding = Holding(
        watching = plays(login),
        recording = withContext(Dispatchers.IO) { login.serverIndex in Handoff.deps(c).database().recordingDao().recordingServerIndexesNow() },
    )

    private suspend fun mayStop(c: Context, name: String): Boolean = withContext(Dispatchers.Main) {
        val ask = Ask(name, SystemClock.elapsedRealtime() + COUNTDOWN_MS)
        _ask.value = ask
        log(c, "asked for the stream here")
        var stay = true
        try {
            if (Handoff.inForeground) runCatching { c.startActivity(askIntent(c)) } else notify(c, name)
            stay = withTimeoutOrNull(COUNTDOWN_MS) { ask.stay.await() } ?: false
        } finally {
            NotificationManagerCompat.from(c).cancel(NOTIFICATION, 0)
            // Letting go, the question stays up until the next screen covers what plays (see stop).
            if (stay) _ask.value = null
        }
        log(c, if (stay) "kept" else "let go")
        !stay
    }

    /** Stops what plays on [login], with a screen over it that says why. */
    private suspend fun stop(c: Context, login: StreamLogin, name: String): Boolean = withContext(Dispatchers.Main) {
        try {
            Handoff.requestClosePlayers(CLOSE_PIP)
            if (addresses().any(login::plays)) AudioOnlyService.stop(c)
            // Whatever plays under it lets go as it does under any other screen, and carries on after it.
            if (Handoff.inForeground) runCatching { c.startActivity(WatchingElsewhereActivity.intent(c, name)) }
            else Toast.makeText(c, "$name is watching now", Toast.LENGTH_LONG).show()
            if (!gone(login, 1_500)) {
                // A movie only pauses in the small player, and holds its connection.
                StreamSlot.playing().filter { address(it)?.let(login::plays) == true }.forEach { it.stop() }
            }
            gone(login, 2_500)
        } finally {
            _ask.value = null
        }
    }

    private suspend fun gone(login: StreamLogin, withinMs: Long): Boolean = withTimeoutOrNull(withinMs) {
        while (addresses().any(login::plays)) delay(100)
        true
    } ?: false

    /** Nothing of MKTV is in front (a small window, or only the sound): asked in a notification. */
    private fun notify(c: Context, name: String) {
        try {
            if (Build.VERSION.SDK_INT >= 26) c.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(NOTIFICATION, "Another device wants to watch", NotificationManager.IMPORTANCE_HIGH))
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val keep = PendingIntent.getActivity(c, 1, askIntent(c).putExtra(TakeoverAskActivity.EXTRA_KEEP, true), flags)
            NotificationManagerCompat.from(c).notify(NOTIFICATION, 0, NotificationCompat.Builder(c, NOTIFICATION)
                .setSmallIcon(com.iptvapp.R.drawable.ic_notification)
                .setContentTitle("$name wants to watch")
                .setContentText("MKTV stops here in ${COUNTDOWN_MS / 1000} seconds.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setTimeoutAfter(COUNTDOWN_MS)
                .setContentIntent(PendingIntent.getActivity(c, 0, askIntent(c), flags))
                .addAction(0, "Keep watching", keep)
                .build())
        } catch (_: SecurityException) {
            // Notifications are off: it stops as it does with nobody there.
        }
    }

    /** Without "the person is leaving", which would put the player in its small window. */
    private fun askIntent(c: Context) = Intent(c, TakeoverAskActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

    // ── The device that was refused ─────────────────────────────────────────

    /** After "Not now" (or a no): a small player, which starts by itself, leaves that login alone for this long. */
    private const val QUIET_SMALL_MS = 10 * 60_000L
    /** The full player goes on to other copies of the channel by itself, and needn't ask for each. */
    private const val QUIET_MS = 60_000L
    private val settledAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun notNow(inquiry: TakeoverAsker.Inquiry) { settledAt[inquiry.login.secret] = SystemClock.elapsedRealtime() }

    /**
     * Who has the login that [address] was refused on, or null when that isn't the question: it is no
     * provider's stream, or this device's own recording has the login. [certain]: the provider said
     * that the account is busy; it is asked otherwise. [small]: for a small player (see [notNow]).
     */
    suspend fun look(context: Context, address: String, certain: Boolean, small: Boolean): TakeoverAsker.Inquiry? = withContext(Dispatchers.IO) {
        val c = context.applicationContext
        val repo = Handoff.deps(c).repository()
        val login = repo.streamLogins().firstOrNull { it.plays(address) } ?: return@withContext null
        if (login.serverIndex in Handoff.deps(c).database().recordingDao().recordingServerIndexesNow()) return@withContext null
        settledAt[login.secret]?.let {
            if (SystemClock.elapsedRealtime() - it < if (small) QUIET_SMALL_MS else QUIET_MS) return@withContext null
        }
        if (!certain && repo.accountLimits(login.serverIndex, forceRefresh = true)?.atLimit != true) return@withContext null
        asker(c).look(login).also { log(c, "login busy, ${it.holders.size} other MKTV using it") }
    }

    suspend fun take(context: Context, inquiry: TakeoverAsker.Inquiry, holder: Holder): Answer = withContext(Dispatchers.IO) {
        asker(context.applicationContext).take(inquiry, holder).also { log(context, "asked for the stream: ${it.name}") }
    }

    private fun asker(c: Context) = TakeoverAsker(store, background, { me(c) })

    private fun log(c: Context, what: String) = IptvApplication.logPlaybackEvent(c.applicationContext, "TAKE OVER: $what")

    /** For Handoff.closePlayers: only a player in its small window over other apps. */
    const val CLOSE_PIP = "pip"
    private const val NOTIFICATION = "takeover"

    fun storeForTest(other: TakeoverStore) { store = other; holder = null; settledAt.clear(); _ask.value = null }
}

private suspend fun runCatchingCancellable(block: suspend () -> Unit) {
    try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
}
