package com.iptvapp.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.iptvapp.R
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.Resource
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo
import java.io.IOException

@HiltWorker
class EpgRefreshWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: XtreamRepository,
    private val db: IptvDatabase,
    private val prefs: PreferencesManager
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannel()
        val notification = androidx.core.app.NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Refreshing EPG")
            .setContentText("Starting...")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result {
        // The automatic refresh lets one that is already going finish first. If that one did the
        // work there is nothing to add; if it failed or was stopped, this one still does it.
        if (inputData.getBoolean(KEY_USE_SAVED_SETTING, false) && going.value > 0) {
            val before = finished.get()
            going.first { it == 0 }
            if (finished.get() != before) return Result.success()
        }
        going.update { it + 1 }
        try {
            return refresh().also { if (it is Result.Success) finished.incrementAndGet() }
        } finally {
            going.update { it - 1 }
        }
    }

    private suspend fun refresh(): Result {
        createNotificationChannel()

        // Only the automatic refresh waits (bounded) while the device is under pressure. A refresh the
        // person started runs at once. A duplicate automatic run while one waits is dropped.
        if (inputData.getBoolean(KEY_USE_SAVED_SETTING, false) &&
            !com.iptvapp.perf.WorkDeferral.shared.awaitCalm("epg_auto_refresh")) return Result.success()
        val missingOnly = resolveMissingOnly(inputData)
        // "Missing" for the automatic refresh: no guide that lasts until the next one is due.
        val coveredUntilMs = System.currentTimeMillis() +
            guideHorizonHours(prefs.epgAutoRefreshHours.first()) * 3_600_000L
        val notificationManager =
            appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Android 12 and later refuse this while MKTV isn't open, which is when the automatic refresh
        // is due. It threw out of here, so on those devices the guide was never refreshed by itself.
        // The refresh works without it, within the time Android gives background work.
        val foreground = try {
            setForeground(getForegroundInfo())
            true
        } catch (e: Exception) {
            com.iptvapp.util.rethrowIfCancelled(e)
            Log.i("EpgRefreshWorker", "Refreshing in the background (${e.javaClass.simpleName})")
            false
        }

        return try {
            db.epgDao().deleteExpiredEpg()

            // Try XMLTV bulk fetch first — silently skipped if provider doesn't support it
            setProgress(Data.Builder()
                .putInt(KEY_PROGRESS, 0)
                .putString(KEY_STATUS, "Fetching XMLTV guide...").build())
            val xmltvCount = repository.fetchXmltvEpg()
            if (xmltvCount > 0) {
                setProgress(Data.Builder()
                    .putInt(KEY_PROGRESS, 5)
                    .putString(KEY_STATUS, "XMLTV: $xmltvCount programs loaded").build())
            }

            setProgress(
                Data.Builder()
                    .putInt(KEY_PROGRESS, 0)
                    .putString(KEY_STATUS, "Loading channel list...")
                    .build()
            )

            val allChannels = db.channelDao().getFavoriteChannels().first()

            val channelsToRefresh = selectChannels(
                allChannels, missingOnly,
                idsWithEpg = { db.epgDao().getStreamIdsWithEpgUntil(coveredUntilMs).toSet() }
            )

            val total = channelsToRefresh.size

            if (total == 0) {
                updateProgress(notificationManager, 100, "EPG already up to date")
                prefs.setLastEpgRefreshTime(System.currentTimeMillis())
                com.iptvapp.util.ShowAlerts.scan(appContext, db, prefs)
                com.iptvapp.util.GameAlerts.schedule(appContext, db, prefs)
                return Result.success(
                    Data.Builder()
                        .putInt(KEY_PROGRESS, 100)
                        .putString(KEY_STATUS, "EPG already up to date")
                        .build()
                )
            }

            channelsToRefresh.forEachIndexed { index, channel ->
                if (isStopped) {
                    updateProgress(notificationManager, 0, "EPG refresh canceled")
                    return Result.failure()
                }

                val beforePercent = (index * 100) / total
                val beforeStatus = "Refreshing ${channel.name}"

                setProgress(
                    Data.Builder()
                        .putInt(KEY_PROGRESS, beforePercent)
                        .putString(KEY_STATUS, beforeStatus)
                        .build()
                )

                val result = repository.fetchEpg(channel.streamId)
                if (result is Resource.Error) {
                    val msg = result.message ?: "Unknown error"
                    Log.w("EpgRefreshWorker", "Skipping ${channel.name}: $msg")
                }

                val done = index + 1
                val percent = (done * 100) / total
                val status = "Refreshing EPG $done of $total ($percent%)"

                setProgress(
                    Data.Builder()
                        .putInt(KEY_PROGRESS, percent)
                        .putString(KEY_STATUS, status)
                        .build()
                )

                updateProgress(notificationManager, percent, status)
            }

            prefs.setLastEpgRefreshTime(System.currentTimeMillis())

            setProgress(
                Data.Builder()
                    .putInt(KEY_PROGRESS, 100)
                    .putString(KEY_STATUS, "EPG refresh complete")
                    .build()
            )

            updateProgress(notificationManager, 100, "EPG refresh complete")
            SeriesRecordingWorker.refresh(appContext)
            // Fresh listings: check them against the user's show alerts.
            com.iptvapp.util.ShowAlerts.scan(appContext, db, prefs)
            com.iptvapp.util.GameAlerts.schedule(appContext, db, prefs)

            Result.success(
                Data.Builder()
                    .putInt(KEY_PROGRESS, 100)
                    .putString(KEY_STATUS, "EPG refresh complete")
                    .build()
            )
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            // Stopped by WorkManager (or the refresh replaced): not a failure to report.
            throw e
        } catch (e: IOException) {
            val errorText = "EPG network error: ${e.message ?: "Unknown"}"
            Log.w("EpgRefreshWorker", errorText, e)
            updateProgress(notificationManager, 0, errorText)
            Result.retry()
        } catch (e: Exception) {
            val errorText = "EPG refresh failed: ${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}"
            Log.e("EpgRefreshWorker", errorText, e)

            setProgress(
                Data.Builder()
                    .putInt(KEY_PROGRESS, 0)
                    .putString(KEY_STATUS, errorText)
                    .build()
            )

            updateProgress(notificationManager, 0, errorText)

            Result.failure(
                Data.Builder()
                    .putInt(KEY_PROGRESS, 0)
                    .putString(KEY_STATUS, errorText)
                    .build()
            )
        } finally {
            // Android takes a foreground service's notification down with it. This one is ours to remove.
            if (!foreground) runCatching { notificationManager.cancel(NOTIFICATION_ID) }
        }
    }

    private fun updateProgress(
        notificationManager: NotificationManager,
        progress: Int,
        status: String
    ) {
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Refreshing EPG")
            .setContentText(status)
            .setOnlyAlertOnce(true)
            .setOngoing(progress in 1..99)
            .setProgress(100, progress.coerceIn(0, 100), false)
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Android 13+ notification permission may be denied.
        } catch (_: Exception) {
            // Keep worker running even if notification display fails.
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "EPG Refresh",
                NotificationManager.IMPORTANCE_LOW
            )

            val notificationManager =
                appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            notificationManager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "epg_refresh_work"
        const val KEY_PROGRESS = "progress"
        const val KEY_STATUS = "status"
        const val KEY_MISSING_ONLY = "missing_only"
        // Set on the automatic (periodic) refresh: read "Only refresh channels missing guide data"
        // when it runs. Automatic refresh used to be scheduled with missing_only hard-coded to true,
        // ignoring the setting.
        const val KEY_USE_SAVED_SETTING = "use_saved_missing_only"

        /**
         * The automatic refresh only fills gaps (favorites whose guide runs out before the next
         * one); a refresh someone asks for uses what it was given, which is the full one.
         * KEY_USE_SAVED_SETTING keeps its name: the periodic work already queued carries it.
         */
        internal fun resolveMissingOnly(input: androidx.work.Data): Boolean =
            input.getBoolean(KEY_USE_SAVED_SETTING, false) || input.getBoolean(KEY_MISSING_ONLY, false)

        /** How far ahead a favorite's guide must reach to be skipped: to the next refresh, at least 6 h. */
        internal fun guideHorizonHours(autoRefreshHours: Int): Int = maxOf(autoRefreshHours, 6)

        /** Favorites to fetch a short guide for: all of them, or only those with no guide rows yet. */
        internal suspend fun <T : com.iptvapp.data.local.entities.ChannelEntity> selectChannels(
            favorites: List<T>, missingOnly: Boolean, idsWithEpg: suspend () -> Set<Int>
        ): List<T> {
            if (!missingOnly) return favorites
            val have = idsWithEpg()
            return favorites.filter { it.streamId !in have }
        }

        /** Refreshes under way in this process, and how many have got to their end. */
        private val going = kotlinx.coroutines.flow.MutableStateFlow(0)
        private val finished = java.util.concurrent.atomic.AtomicInteger()

        private const val CHANNEL_ID = "epg_refresh_channel"
        private const val NOTIFICATION_ID = 3001
    }
}