package com.iptvapp.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A preferences file that can't be read (corrupted by a crash mid-write, a full disk, a bad
 * restore) used to throw on every read, so MKTV failed at startup every time until its data was
 * cleared. It is replaced with defaults instead. The whole store has to go — a corrupted protobuf
 * can't be partly read — so this means signing in again; databases and other files are untouched.
 * Only the exception type is logged (the file holds the login).
 */
internal val prefsCorruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { e ->
    android.util.Log.w("PreferencesManager", "Settings file unreadable (${e.javaClass.simpleName}); reset to defaults")
    emptyPreferences()
}

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "iptv_prefs",
    corruptionHandler = prefsCorruptionHandler
)

/**
 * The latest settings, kept in memory for the few places that need a value synchronously (building
 * a player, scheduling a reminder). Reading DataStore there meant runBlocking on the main thread,
 * including DataStore's first disk read. Collection starts with the first PreferencesManager
 * (Application start), so by the time any screen asks the snapshot is loaded; until then a read
 * falls back to the old blocking read, so a value is never guessed from a default. One per process,
 * like the DataStore itself.
 */
internal object PrefsSnapshot {
    private val latest = kotlinx.coroutines.flow.MutableStateFlow<Preferences?>(null)
    @Volatile private var started = false

    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            val app = context.applicationContext
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                // A read error keeps the last good settings and tries again (1 s, 2 s … up to 30 s)
                // rather than ending the snapshot, which would serve stale values until restart.
                // Corruption never gets here: prefsCorruptionHandler resets the file first.
                app.dataStore.data
                    .retryWhen { e, attempt ->
                        if (e !is IOException) return@retryWhen false
                        kotlinx.coroutines.delay(minOf(30_000L, 1_000L shl minOf(attempt, 5L).toInt()))
                        true
                    }
                    .collect { latest.value = it }
            }
        }
    }

    fun <T> read(context: Context, value: (Preferences) -> T): T {
        start(context)
        val prefs = latest.value ?: kotlinx.coroutines.runBlocking {
            context.applicationContext.dataStore.data
                .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
                .first()
        }
        return value(prefs)
    }

    /** Tests: suspends until the snapshot satisfies [predicate]. */
    internal suspend fun awaitForTest(predicate: (Preferences) -> Boolean) {
        latest.first { it != null && predicate(it) }
    }
}

// Top-level (not in the private Keys object below) so ChannelTimerScheduler — a plain object with
// no Hilt injection, used from BroadcastReceiver-adjacent code that schedules AlarmManager
// reminders — can read it directly via the same Context.dataStore extension, without needing a
// full PreferencesManager instance.
val REMINDER_LEAD_MINUTES_KEY = intPreferencesKey("reminder_lead_minutes")

data class ServerCredentials(
    val serverUrl: String,
    val username: String,
    val password: String,
    val isLoggedIn: Boolean
)

// PreferencesManager.livePlaybackActiveServerIndex: one per process, gone with it.
private val livePlaybackNow = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)

@Singleton
class PreferencesManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    init { PrefsSnapshot.start(context) }
    private fun launcherMissingKey(credentials: ServerCredentials, kind: String) = kind + com.iptvapp.tv.LauncherLink.token(
        com.iptvapp.tv.LauncherLinkKey.get(context), com.iptvapp.tv.LauncherLink.movieIdentity(credentials.serverUrl, credentials.username, 0))
    fun launcherUnavailable(credentials: ServerCredentials, kind: String): Set<Int> =
        context.getSharedPreferences("launcher_missing", 0).getStringSet(launcherMissingKey(credentials, kind), emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
    fun updateLauncherAvailability(credentials: ServerCredentials, kind: String, available: Sequence<Int>, candidates: List<Int>) {
        val missing = (launcherUnavailable(credentials, kind) + candidates).toMutableSet()
        available.forEach { missing.remove(it) } // Reuses normal refresh results; no launcher catalog request.
        context.getSharedPreferences("launcher_missing", 0).edit().putStringSet(launcherMissingKey(credentials, kind), missing.take(1000).map { it.toString() }.toSet()).apply()
        com.iptvapp.tv.TvHomeIntegration.request()
    }
    /** Remembers for a week that this login's list was too big for this device; one that loads ([error] null) forgets it. */
    fun noteCatalogSize(credentials: ServerCredentials, kind: String, error: Throwable?) {
        if (error != null && error !is com.iptvapp.data.api.CatalogTooBig) return
        val stored = context.getSharedPreferences("catalog_too_big", 0)
        val key = launcherMissingKey(credentials, kind)
        if (error != null) stored.edit().putLong(key, System.currentTimeMillis()).apply()
        else if (stored.contains(key)) stored.edit().remove(key).apply()
    }
    fun catalogWasTooBig(credentials: ServerCredentials, kind: String): Boolean {
        val at = context.getSharedPreferences("catalog_too_big", 0).getLong(launcherMissingKey(credentials, kind), 0L)
        return at != 0L && System.currentTimeMillis() - at in 0..7 * 24 * 60 * 60_000L
    }
    /**
     * This device in watch progress (WatchState.device): random, only breaks exact ties. Kept apart
     * from the settings so no backup or setup copy gives two devices the same one.
     */
    fun watchDeviceId(): String = context.getSharedPreferences("watch_device", Context.MODE_PRIVATE).let { p ->
        p.getString("id", null) ?: java.util.UUID.randomUUID().toString().filter { it != '-' }.take(10).also { p.edit().putString("id", it).apply() }
    }

    fun rememberLauncherEpisode(credentials: ServerCredentials, id: Int, season: Int, episode: Int) {
        com.iptvapp.tv.LauncherEpisodeCache.remember(context, credentials, id, season, episode)
    }
    fun cacheLauncherEpisodes(credentials: ServerCredentials, id: Int, info: com.iptvapp.data.api.SeriesInfo) {
        com.iptvapp.tv.LauncherEpisodeCache.save(context, credentials, id, info)
    }


    // Synchronous reads for code that can't suspend (player builders). Same defaults as the flows
    // below — each flow and its *Now() share one reader function.
    fun subtitlesEnabledNow() = PrefsSnapshot.read(context, readSubtitlesEnabled)
    fun preferredAudioLanguageNow() = PrefsSnapshot.read(context, readPreferredAudioLanguage)
    fun preferredSubtitleLanguageNow() = PrefsSnapshot.read(context, readPreferredSubtitleLanguage)
    /** Whether the next player builds with the bigger buffer: On, or Auto during a session boost. */
    fun extraBufferingEnabledNow() = PrefsSnapshot.read(context, readExtraBufferingEnabled)
    fun extraBufferingModeNow() = PrefsSnapshot.read(context, readExtraBufferingMode)
    fun autoBackupFeedNow() = PrefsSnapshot.read(context, readAutoBackupFeed)
    fun smartChannelDisplayNow() = PrefsSnapshot.read(context, readSmartChannelDisplay)
    fun smartAutoBackupNow() = PrefsSnapshot.read(context, readSmartAutoBackup)
    fun smartPreferHealthyNow() = PrefsSnapshot.read(context, readSmartPreferHealthy)
    fun timeshiftMinutesNow() = PrefsSnapshot.read(context, readTimeshiftMinutes)
    fun sportsModeNow() = PrefsSnapshot.read(context, readSportsMode)
    fun frameRateMatchNow() = PrefsSnapshot.read(context, readFrameRateMatch)
    fun seekPreviewPicturesNow() = PrefsSnapshot.read(context, readSeekPreviewPictures)
    fun seekPreviewOneStreamNow() = PrefsSnapshot.read(context, readSeekPreviewOneStream)
    fun pictureModeNow() = PrefsSnapshot.read(context, readPictureMode)
    fun tvHomeMiniPlayerModeNow() = PrefsSnapshot.read(context, readTvHomeMiniPlayerMode)
    fun sportsScoreOverlayNow() = PrefsSnapshot.read(context, readSportsScoreOverlay)
    fun favoriteTeamsNow() = PrefsSnapshot.read(context, readFavoriteTeams)
    fun tunneledPlaybackEnabledNow() = PrefsSnapshot.read(context, readTunneledPlaybackEnabled)
    fun dv7FallbackEnabledNow() = PrefsSnapshot.read(context, readDv7FallbackEnabled)
    fun audioPassthroughFallbackEnabledNow() = PrefsSnapshot.read(context, readAudioPassthroughFallbackEnabled)
    fun channelAudioDelayNow(key: String): Int = com.iptvapp.util.ChannelAudioDelay.delayMs(
        PrefsSnapshot.read(context) { it[Keys.CHANNEL_AUDIO_DELAY_MS] ?: "" },
        key,
    )
    suspend fun setChannelAudioDelay(key: String, ms: Int) {
        context.dataStore.edit { prefs ->
            val stored = prefs[Keys.CHANNEL_AUDIO_DELAY_MS] ?: ""
            prefs[Keys.CHANNEL_AUDIO_DELAY_MS] = com.iptvapp.util.ChannelAudioDelay.write(stored, key, ms)
        }
    }
    /** Saved audio and subtitle offsets of one channel or video (PlaybackSync keys); zero when none. */
    fun playbackSyncNow(key: String): com.iptvapp.util.PlaybackSync.Offsets = try {
        com.iptvapp.util.PlaybackSync.read(PrefsSnapshot.read(context) { it[Keys.PLAYBACK_SYNC] ?: "" }, key)
    } catch (_: Exception) {
        // A damaged entry never stops playback: it reads as no offset.
        com.iptvapp.util.PlaybackSync.Offsets()
    }
    suspend fun setPlaybackSync(key: String, offsets: com.iptvapp.util.PlaybackSync.Offsets) {
        context.dataStore.edit { prefs ->
            val stored = prefs[Keys.PLAYBACK_SYNC] ?: ""
            prefs[Keys.PLAYBACK_SYNC] = com.iptvapp.util.PlaybackSync.write(stored, key, offsets)
        }
    }
    fun dataSaverEnabledNow() = PrefsSnapshot.read(context, readDataSaverEnabled)
    fun pipEnabledNow() = PrefsSnapshot.read(context, readPipEnabled)
    fun silentSelfUpdateEnabledNow() = PrefsSnapshot.read(context, readSilentSelfUpdateEnabled)
    fun screensaverSettingsNow() = PrefsSnapshot.read(context, readScreensaverSettings)
    private val readScreensaverSettings = { p: Preferences ->
        com.iptvapp.screensaver.ScreensaverSettings.fromJson(p[Keys.INTERACTIVE_SCREENSAVER])
    }

    private val readSilentSelfUpdateEnabled = { p: Preferences -> p[Keys.SILENT_SELF_UPDATE_ENABLED] ?: false }
    private val readTunneledPlaybackEnabled = { p: Preferences -> p[Keys.TUNNELED_PLAYBACK_ENABLED] ?: false }
    private val readDv7FallbackEnabled = { p: Preferences -> p[Keys.DV7_FALLBACK_ENABLED] ?: false }
    private val readAudioPassthroughFallbackEnabled = { p: Preferences -> p[Keys.AUDIO_PASSTHROUGH_FALLBACK_ENABLED] ?: false }
    private val readExtraBufferingMode = { p: Preferences -> ExtraBuffering.resolve(p[Keys.EXTRA_BUFFERING_MODE], p[Keys.EXTRA_BUFFERING_ENABLED]) }
    private val readExtraBufferingEnabled = { p: Preferences -> ExtraBuffering.effective(readExtraBufferingMode(p)) }
    private val readAutoBackupFeed = { p: Preferences -> p[Keys.AUTO_BACKUP_FEED] ?: true }
    private val readCombineDuplicates = { p: Preferences -> p[Keys.COMBINE_DUPLICATES] ?: true }
    private val readSmartChannelDisplay = { p: Preferences -> p[Keys.SMART_CHANNEL_DISPLAY] ?: com.iptvapp.util.SmartChannels.DISPLAY_OFF }
    private val readSmartAutoBackup = { p: Preferences -> p[Keys.SMART_AUTO_BACKUP] ?: com.iptvapp.util.SmartChannels.BACKUP_OFF }
    private val readSmartPreferHealthy = { p: Preferences -> p[Keys.SMART_PREFER_HEALTHY] ?: com.iptvapp.util.SmartChannels.PREFER_SELECTED }
    private val readTimeshiftMinutes = { p: Preferences -> normalizeTimeshiftMinutes(p[Keys.TIMESHIFT_MINUTES] ?: 30) }
    private val readSportsMode = { p: Preferences -> com.iptvapp.util.SportsMode.normalizeSetting(p[Keys.SPORTS_MODE] ?: 0) }
    private val readSeekPreviewPictures = { p: Preferences -> p[Keys.SEEK_PREVIEW_PICTURES] ?: true }
    private val readSeekPreviewOneStream = { p: Preferences -> p[Keys.SEEK_PREVIEW_ONE_STREAM] ?: false }
    private val readFrameRateMatch = { p: Preferences ->
        com.iptvapp.util.FrameRateMatch.normalize(p[Keys.FRAME_RATE_MATCH] ?: com.iptvapp.util.FrameRateMatch.DEFAULT)
    }
    private val readTvHomeMiniPlayerMode = { p: Preferences -> com.iptvapp.data.home.TvHomeMiniMode.of(p[Keys.TV_HOME_MINI_PLAYER_MODE]).key }
    private val readPictureMode = { p: Preferences -> com.iptvapp.util.PictureMode.normalize(p[Keys.PICTURE_MODE] ?: com.iptvapp.util.PictureMode.AUTO) }
    private val readSportsScoreOverlay = { p: Preferences -> p[Keys.SPORTS_SCORE_OVERLAY] ?: true }
    private val readFavoriteTeams = { p: Preferences -> com.iptvapp.util.SportsMode.normalizeStoredTeams(p[Keys.FAVORITE_TEAMS] ?: "") }
    private val readSubtitlesEnabled = { p: Preferences -> p[Keys.SUBTITLES_ENABLED] ?: true }
    private val readPreferredAudioLanguage = { p: Preferences -> p[Keys.PREFERRED_AUDIO_LANGUAGE] ?: "" }
    private val readPreferredSubtitleLanguage = { p: Preferences -> p[Keys.PREFERRED_SUBTITLE_LANGUAGE] ?: "" }
    private val readPipEnabled = { p: Preferences -> p[Keys.PIP_ENABLED] ?: true }
    private val readDataSaverEnabled = { p: Preferences -> p[Keys.DATA_SAVER_ENABLED] ?: false }

    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val EPG_URLS = stringPreferencesKey("epg_urls")
        val USERNAME = stringPreferencesKey("username")
        val PASSWORD = stringPreferencesKey("password")
        val IS_LOGGED_IN = booleanPreferencesKey("is_logged_in")
        val PREFERRED_FORMAT = stringPreferencesKey("preferred_format")
        // ISO 639-2 codes (e.g. "eng", "spa"), empty string = no preference/auto.
        val PREFERRED_AUDIO_LANGUAGE = stringPreferencesKey("preferred_audio_language")
        val PREFERRED_SUBTITLE_LANGUAGE = stringPreferencesKey("preferred_subtitle_language")
        // The viewer's own OpenSubtitles consumer key. Left out of settings backup so a
        // shared backup file does not carry it. A username spends that account's downloads.
        val OPENSUBTITLES_API_KEY = stringPreferencesKey("opensubtitles_api_key")
        val OPENSUBTITLES_USERNAME = stringPreferencesKey("opensubtitles_username")
        val OPENSUBTITLES_PASSWORD = stringPreferencesKey("opensubtitles_password")
        // Folder name under Environment.DIRECTORY_MOVIES that recordings are saved to via
        // MediaStore (e.g. "MKTV" -> Movies/MKTV) — see RecordingFolderName kdoc.
        val RECORDING_FOLDER_NAME = stringPreferencesKey("recording_folder_name")
        // 0 = disabled. Otherwise recordings older than this many days are auto-deleted
        // (file + DB row) by RecordingCleanupWorker.
        val AUTO_DELETE_RECORDINGS_DAYS = intPreferencesKey("auto_delete_recordings_days")
        // How a finished recording is re-encoded (v7.01): "compact" (H.265 where the device can encode it,
        // about half the size), "standard" (the H.264 tier every recording used before) or "original".
        val RECORDING_SIZE = stringPreferencesKey("recording_size")
        // 0 = disabled. Otherwise in-progress Continue Watching entries (movies/series) whose
        // last watch activity is older than this many days are auto-cleared (dismissed, same as
        // a manual long-press-to-remove) by ContinueWatchingCleanupWorker.
        val AUTO_CLEAR_CONTINUE_WATCHING_DAYS = intPreferencesKey("auto_clear_continue_watching_days")
        val CRASH_REPORTING_ENABLED = booleanPreferencesKey("crash_reporting_enabled")
        val EPG_URL = stringPreferencesKey("epg_url")
        val LAST_EPG_REFRESH_TIME = longPreferencesKey("last_epg_refresh_time")
        val EPG_AUTO_REFRESH_HOURS = intPreferencesKey("epg_auto_refresh_hours")
        val EPG_REFRESH_MISSING_ONLY = booleanPreferencesKey("epg_refresh_missing_only")
        val USA_ONLY_CHANNELS = booleanPreferencesKey("usa_only_channels")
        // The USA Only setting each stored channel list was downloaded with ("on"/"off"; unset = before
        // v7.17, when USA Only only hid channels) — a mismatch makes that list stale.
        val LISTS_USA_ONLY_PRIMARY = stringPreferencesKey("lists_usa_only_primary")
        val LISTS_USA_ONLY_MERGED = stringPreferencesKey("lists_usa_only_merged")
        // Community Stream Health Feed opt-in — OFF by default. Gates every single Firestore
        // write CommunityHealthManager makes; see its kdoc for exactly what is/isn't uploaded
        // (never raw provider URLs/credentials, only a hashed host + channel name + error type).
        val COMMUNITY_HEALTH_SHARING_ENABLED = booleanPreferencesKey("community_health_sharing_enabled")
        val SHOW_MOVIES = booleanPreferencesKey("show_movies")
        val SHOW_SERIES = booleanPreferencesKey("show_series")
        val SHOW_WATCHING = booleanPreferencesKey("show_watching")
        // Off by default: the Providers screen merges several providers, and most people have one.
        val SHOW_PROVIDERS = booleanPreferencesKey("show_providers")
        val FAVORITE_LIVE_CATEGORY_IDS = stringSetPreferencesKey("favorite_live_category_ids")
        // Keyed "$serverIndex:$categoryId" — plain categoryId isn't unique across servers,
        // two different providers can reuse the same category id string.
        val FAVORITE_MERGED_CATEGORY_IDS = stringSetPreferencesKey("favorite_merged_category_ids")
        val PENDING_FAV_CHANNEL_IDS = stringSetPreferencesKey("pending_fav_channel_ids")
        // Set by first-time setup once live channels are in: Home still owes the movies / series load.
        val FIRST_SETUP_CATALOG_PENDING = booleanPreferencesKey("first_setup_catalog_pending")
        val FIRST_SETUP_CATALOG_TRIES = intPreferencesKey("first_setup_catalog_tries")
        // Restored custom channel numbers ("streamId|number") for channels not loaded yet.
        val PENDING_CUSTOM_CHANNEL_NUMBERS = stringSetPreferencesKey("pending_custom_channel_numbers")
        // Movie / series favorites carried into the primary on a provider switch (see
        // XtreamRepository.capturePendingPrimaryFavoritesFrom).
        val PENDING_FAV_VOD_IDS = stringSetPreferencesKey("pending_fav_vod_ids")
        val PENDING_FAV_SERIES_IDS = stringSetPreferencesKey("pending_fav_series_ids")
        // "url|user" of the provider those two sets came from — applied only while it's the primary.
        val PENDING_FAV_VOD_SERIES_OWNER = stringPreferencesKey("pending_fav_vod_series_owner")
        // Restored from a backup before that provider's channels have ever been fetched, so
        // there's nothing to mark favorite yet — applied opportunistically the next time that
        // server's channels are refreshed. Keyed "$serverUrl|$streamId" (server URL, not
        // serverIndex — a restore can land on a device where providers are configured in a
        // different order, same reasoning as SyncManager's cross-device provider matching).
        val PENDING_MERGED_FAVORITES = stringSetPreferencesKey("pending_merged_favorites")
        // Keyed "$serverUrl|$categoryId"
        val PENDING_MERGED_FAVORITE_CATEGORIES = stringSetPreferencesKey("pending_merged_favorite_categories")
        // Keyed "$serverUrl|$streamId|$folderName"
        val PENDING_MERGED_CHANNEL_FOLDERS = stringSetPreferencesKey("pending_merged_channel_folders")
        // VOD/Series equivalents of the two keys above — no category-equivalent exists for
        // either (MergedVodDao/MergedSeriesDao have no per-category favorite concept).
        // Keyed "$serverUrl|$streamId"
        val PENDING_MERGED_VOD_FAVORITES = stringSetPreferencesKey("pending_merged_vod_favorites")
        // Keyed "$serverUrl|$streamId|$folderName"
        val PENDING_MERGED_VOD_FOLDERS = stringSetPreferencesKey("pending_merged_vod_folders")
        // Keyed "$serverUrl|$seriesId"
        val PENDING_MERGED_SERIES_FAVORITES = stringSetPreferencesKey("pending_merged_series_favorites")
        // Keyed "$serverUrl|$seriesId|$folderName"
        val PENDING_MERGED_SERIES_FOLDERS = stringSetPreferencesKey("pending_merged_series_folders")
        // Hidden categories in Providers > Movies/Series — a genuinely separate concept from
        // FAVORITE_MERGED_CATEGORY_IDS (pinning reorders to the top; hiding removes from the
        // list entirely). Independent per mode, keyed "$serverIndex:$categoryId" for local use
        // exactly like FAVORITE_MERGED_CATEGORY_IDS.
        val HIDDEN_MERGED_VOD_CATEGORY_IDS = stringSetPreferencesKey("hidden_merged_vod_category_ids")
        val HIDDEN_MERGED_SERIES_CATEGORY_IDS = stringSetPreferencesKey("hidden_merged_series_category_ids")
        // Survives a true cold boot (process death), unlike HomeViewModel's savedMiniPlayerState
        // which only survives a rotation-triggered recreation — so onCreate can route back to
        // wherever the last-played LIVE channel actually lives (Favorites vs. Providers' server/
        // category) even after the app was fully killed and relaunched. -1/-1 = primary channel
        // (same sentinel convention as everywhere else), matching MiniPlayerState's shape.
        val LAST_PLAYED_SERVER_INDEX = intPreferencesKey("last_played_server_index")
        val LAST_PLAYED_STREAM_ID = intPreferencesKey("last_played_stream_id")
        // Unlike LAST_PLAYED_SERVER_INDEX/STREAM_ID above (which persist as a "most recent
        // channel" marker and are never cleared), this reflects whether a LIVE channel is
        // actually playing right now — set when PlayerActivity starts live playback, cleared in
        // onDestroy (not onStop, so it survives rotation/PiP). Used to warn when scheduling a
        // recording against the same provider a live stream is actively using.
        val LIVE_PLAYBACK_ACTIVE_SERVER_INDEX = intPreferencesKey("live_playback_active_server_index")
        // Restore/sync-down pending equivalents, keyed "$serverUrl|$categoryId" like
        // PENDING_MERGED_FAVORITE_CATEGORIES — applied once the URL resolves to a local
        // serverIndex (doesn't need that server's categories to actually be fetched yet, unlike
        // the favorites pending keys which need a local row to mark isFavorite on).
        val PENDING_HIDDEN_MERGED_VOD_CATEGORIES = stringSetPreferencesKey("pending_hidden_merged_vod_categories")
        val PENDING_HIDDEN_MERGED_SERIES_CATEGORIES = stringSetPreferencesKey("pending_hidden_merged_series_categories")
        // Applied once the new PRIMARY provider's channels are fetched, when switching TO a
        // provider that already had secondary-provider favorites recorded (see
        // XtreamRepository's Switch handling in SettingsActivity/TvSettingsActivity) — those
        // don't automatically become primary favorites just because the provider's role
        // changed, so this carries the folder name across the same way restore does.
        // Keyed "$streamId|$folderName" (no server URL prefix needed — this only ever applies
        // to the CURRENT primary once switched).
        val PENDING_PRIMARY_CHANNEL_FOLDERS = stringSetPreferencesKey("pending_primary_channel_folders")
        val EXTRA_SERVERS = stringPreferencesKey("extra_servers")
        val SERVER_NICKNAME = stringPreferencesKey("server_nickname")
    
        val ACTIVE_SERVER_INDEX = intPreferencesKey("active_server_index")
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val SYNC_GIST_ID = stringPreferencesKey("sync_gist_id")
        val SAVED_PAIRING_CODES = stringPreferencesKey("saved_pairing_codes")
        // Recent Channels drawer (util/RecentChannels): newest first, ids + names + logos only.
        val RECENT_CHANNELS = stringPreferencesKey("recent_channels")
        val LAST_SYNC_TIME = longPreferencesKey("last_sync_time")
        val EXTERNAL_PLAYER = stringPreferencesKey("external_player")
        val DOH_ENABLED = booleanPreferencesKey("doh_enabled")
        val PIP_ENABLED = booleanPreferencesKey("pip_enabled")
        val DOH_PROVIDER = stringPreferencesKey("doh_provider")
        val CHANNEL_SORT_MODE = intPreferencesKey("channel_sort_mode")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        // New-episode push notifications — off by default (opt-in), same shape as
        // AUTO_BACKUP_ENABLED. NEW_EPISODE_LAST_SEEN_COUNTS stores a JSON object
        // {"<seriesId>": <lastKnownEpisodeCount>} — see getNewEpisodeLastSeenCounts/
        // setNewEpisodeLastSeenCount below, same JSONObject-as-string convention EPG_URLS uses.
        val NEW_EPISODE_NOTIFICATIONS_ENABLED = booleanPreferencesKey("new_episode_notifications_enabled")
        val NEW_EPISODE_LAST_SEEN_COUNTS = stringPreferencesKey("new_episode_last_seen_counts")
        val LAST_CHANNELS_FETCH_TIME = longPreferencesKey("last_channels_fetch_time")
        val PRE_WARM_ON_FOCUS = booleanPreferencesKey("pre_warm_on_focus")
        val LAST_MERGED_CHANNELS_REFRESH = longPreferencesKey("last_merged_channels_refresh")
        val LAST_EXTRA_CATALOG_REFRESH = longPreferencesKey("last_extra_catalog_refresh")
        val LAST_EXTRA_CATALOG_ATTEMPT = longPreferencesKey("last_extra_catalog_attempt")
        val ACCENT_COLOR = stringPreferencesKey("accent_color")
        // Empty = no gradient, accentColor is used as a plain solid color everywhere (unchanged
        // legacy behavior). Set only by the named gradient presets (Sunset/Ocean/etc.) — the
        // gradient is only ever rendered on surfaces that can actually show one (focus rings,
        // tab indicator); everywhere else (text color, progress tints) still just uses
        // accentColor's single value as the solid fallback, since those can't render a gradient.
        val ACCENT_COLOR_END = stringPreferencesKey("accent_color_end")
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        val TRAKT_ACCESS_TOKEN = stringPreferencesKey("trakt_access_token")
        val TRAKT_REFRESH_TOKEN = stringPreferencesKey("trakt_refresh_token")
        val TRAKT_TOKEN_EXPIRES_AT = longPreferencesKey("trakt_token_expires_at")
        val SUBTITLE_SIZE_SCALE = floatPreferencesKey("subtitle_size_scale")
        val SUBTITLE_VERTICAL_OFFSET_DP = intPreferencesKey("subtitle_vertical_offset_dp")
        val SUBTITLE_BOLD = booleanPreferencesKey("subtitle_bold")
        val SUBTITLE_TEXT_COLOR = intPreferencesKey("subtitle_text_color")
        val SUBTITLE_BACKGROUND_COLOR = intPreferencesKey("subtitle_background_color")
        val SUBTITLE_OUTLINE_ENABLED = booleanPreferencesKey("subtitle_outline_enabled")
        val SUBTITLE_OUTLINE_COLOR = intPreferencesKey("subtitle_outline_color")
        val SUBTITLES_ENABLED = booleanPreferencesKey("subtitles_enabled")
        val TUNNELED_PLAYBACK_ENABLED = booleanPreferencesKey("tunneled_playback_enabled")
        val DV7_FALLBACK_ENABLED = booleanPreferencesKey("dv7_fallback_enabled")
        val AUDIO_PASSTHROUGH_FALLBACK_ENABLED = booleanPreferencesKey("audio_passthrough_fallback_enabled")
        // Per-channel sound timing, "serverIndex:streamId=ms". Left out of settings backup:
        // the delay belongs to this TV, not to a shared backup.
        val CHANNEL_AUDIO_DELAY_MS = stringPreferencesKey("channel_audio_delay_ms")
        // Audio & Subtitle Sync: saved offsets per channel (subtitles) and per video (both); see PlaybackSync.
        val PLAYBACK_SYNC = stringPreferencesKey("playback_sync_offsets")
        val AUTOPLAY_NEXT_EPISODE_ENABLED = booleanPreferencesKey("autoplay_next_episode_enabled")
        val PREFER_RELIABLE_COPY = booleanPreferencesKey("prefer_reliable_copy")
        val SHOW_ALERT_KEYWORDS = stringPreferencesKey("show_alert_keywords")
        val CHANNEL_ZAP_DEBOUNCE_MS = intPreferencesKey("channel_zap_debounce_ms")
        val LIVE_RECONNECT_SPEED = stringPreferencesKey("live_reconnect_speed")
        // Settings → Interactive Screensaver, one JSON value (ScreensaverSettings).
        val INTERACTIVE_SCREENSAVER = stringPreferencesKey("interactive_screensaver")
        val SILENT_SELF_UPDATE_ENABLED = booleanPreferencesKey("silent_self_update_enabled")
        val EXTRA_BUFFERING_ENABLED = booleanPreferencesKey("extra_buffering_enabled")
        // v8.59: Auto / On / Off. Absent means the boolean above decides (see ExtraBuffering.resolve).
        val EXTRA_BUFFERING_MODE = stringPreferencesKey("extra_buffering_mode")
        // Move a live channel that keeps stalling to another provider's copy of it. On by default.
        val AUTO_BACKUP_FEED = booleanPreferencesKey("auto_backup_feed")
        // One row per channel in category lists; see DuplicateChannels. On by default.
        val COMBINE_DUPLICATES = booleanPreferencesKey("combine_duplicates")
        // Smart Channels. Off until the viewer turns grouping on. Separate from combine_duplicates.
        val SMART_CHANNEL_DISPLAY = intPreferencesKey("smart_channel_display")
        val SMART_AUTO_BACKUP = intPreferencesKey("smart_auto_backup")
        val SMART_PREFER_HEALTHY = intPreferencesKey("smart_prefer_healthy")
        // League to network for the Sports screen ("NBA" -> "ESPN"); see SportsFinder.decodePreferred.
        val SPORTS_PREFERRED_NETWORKS = stringPreferencesKey("sports_preferred_networks")
        // Customized Home (HomeLayout JSON), one per form factor. Arrangement only, no credentials.
        val HOME_LAYOUT_TV = stringPreferencesKey("home_layout_tv")
        val HOME_LAYOUT_PHONE = stringPreferencesKey("home_layout_phone")
        // TV sidebar order and Shown/Hidden (TvSidebar JSON array of {id, visible}). Screen preference only.
        val TV_SIDEBAR_CONFIG = stringPreferencesKey("tv_sidebar_config")
        // Viewing persona preset (ViewingPersona id), per form factor. Absent = Custom.
        val HOME_PERSONA_TV = stringPreferencesKey("home_persona_tv")
        val HOME_PERSONA_PHONE = stringPreferencesKey("home_persona_phone")
        // Home card size (CardDensity id): compact, standard or expanded. Absent = standard.
        val CARD_DENSITY = stringPreferencesKey("home_card_density")
        // App base theme (AppBaseTheme id): oled_black, midnight_navy or charcoal_dark. Absent = oled_black.
        val BASE_THEME = stringPreferencesKey("app_base_theme")
        // Personalize MKTV → Interface (InterfaceMode). Absent = Classic. Belongs to the profile.
        val INTERFACE_MODE = stringPreferencesKey("interface_mode")
        // Settings → Accessibility (AccessibilitySettings). Each absent value follows SENIOR_MODE
        // (absent = off); the card size Senior Mode replaced is kept to put back when it goes off.
        val SENIOR_MODE = booleanPreferencesKey("accessibility_senior_mode_enabled")
        val UI_FONT_SCALE = floatPreferencesKey("accessibility_font_scale")
        val EXTENDED_OSD_TIMEOUT = booleanPreferencesKey("accessibility_extended_osd_timeout")
        val HIGH_CONTRAST_FOCUS = booleanPreferencesKey("accessibility_high_contrast_focus")
        val SENIOR_PREV_CARD_DENSITY = stringPreferencesKey("accessibility_senior_prev_card_density")
        // Viewing profiles (data/profile): the list (JSON), whose data is live now, whether that
        // profile is a Kids one (so every screen can filter without parsing the list), and
        // "Who's watching?" at start (absent = ask once there are two or more profiles).
        val PROFILES_JSON = stringPreferencesKey("profiles_json")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("profiles_active_id")
        val ACTIVE_PROFILE_KIDS = booleanPreferencesKey("profiles_active_kids")
        val ASK_PROFILE_ON_START = booleanPreferencesKey("profiles_ask_on_start")
        // Settings → Channel Numbers: which number channels show (LcnMode id; absent = custom_first)
        // and whether the player tunes by typed digits (absent = on).
        val LCN_MODE = stringPreferencesKey("channel_lcn_mode")
        val DIRECT_NUMBER_TUNING = booleanPreferencesKey("channel_direct_number_tuning")
        // Smart Rows (SmartRows): cards per automatic row (10, 20 or 30; absent = 20), hiding every
        // empty row (absent = on), and leaving 90%-watched items out of Continue Watching (absent = on).
        val SMART_ROW_LIMIT = intPreferencesKey("home_smart_row_limit")
        val AUTO_COLLAPSE_EMPTY_ROWS = booleanPreferencesKey("home_auto_collapse_empty_rows")
        val CONTINUE_WATCHING_HIDE_COMPLETED = booleanPreferencesKey("home_continue_watching_hide_completed")
        val TOP_FAVORITES = stringPreferencesKey("top_favorites")
        // Notify when a favorite team's game starts (GameAlerts). On by default; only teams the viewer picked.
        val GAME_ALERTS = booleanPreferencesKey("game_alerts")
        // The player's score corner and close-game heads-up (ScoreBug). On by default.
        val LIVE_SCORES = booleanPreferencesKey("live_scores")
        // Saved Mosaic layouts as JSON (see MosaicLayouts), and the name of the one last opened.
        val MOSAIC_LAYOUTS = stringPreferencesKey("mosaic_layouts")
        val MOSAIC_LAST_LAYOUT = stringPreferencesKey("mosaic_last_layout")
        // Live timeshift window in minutes. 0 is off. Anything else snaps to 15, 30, or 60.
        val TIMESHIFT_MINUTES = intPreferencesKey("timeshift_minutes")
        // Sports Mode: 0 off, 1 games, 2 all live. Off leaves the normal live buffer alone.
        val SPORTS_MODE = intPreferencesKey("sports_mode")
        // When the player switches the TV's display mode to the video's frame rate. See FrameRateMatch.
        val FRAME_RATE_MATCH = intPreferencesKey("frame_rate_match")
        // Seek preview pictures (ThumbnailPreviewManager): on means "when the video allows it".
        val SEEK_PREVIEW_PICTURES = booleanPreferencesKey("seek_preview_pictures")
        // Experimental: pictures from a provider film even on a one-stream account (a brief second connection).
        val SEEK_PREVIEW_ONE_STREAM = booleanPreferencesKey("seek_preview_one_stream")
        // Random, this device only: hashes a non-Xtream address into a thumbnail cache key.
        val SEEK_PREVIEW_SALT = stringPreferencesKey("seek_preview_salt")
        // Picture profile: 0 auto, 1 sports, 2 movie, 3 standard. Auto follows the programme.
        val PICTURE_MODE = intPreferencesKey("picture_mode")
        // TV Home's mini player: "hero", "compact" or "off" (TvHomeMiniMode).
        val TV_HOME_MINI_PLAYER_MODE = stringPreferencesKey("tv_home_mini_player_mode")
        // When a guide title already contains a score, Sports Mode can show it. Default on.
        val SPORTS_SCORE_OVERLAY = booleanPreferencesKey("sports_score_overlay")
        // Newline-separated team names, capped by SportsMode. Shortcuts on the sports list.
        val FAVORITE_TEAMS = stringPreferencesKey("favorite_teams")
        val ENGLISH_ONLY_MOVIES = booleanPreferencesKey("english_only_movies")
        val PROVIDER_GROUP_ORDER = booleanPreferencesKey("provider_group_order")
        // Favorites' "Other" genre chip is user-renameable (long-press) — the internal genre
        // key GenreClassifier.OTHER never changes (matching/filtering still keys off it), this
        // just overrides the label shown on the chip itself.
        val FAVORITE_OTHER_GENRE_LABEL = stringPreferencesKey("favorite_other_genre_label")
        // One-time flag — see XtreamRepository.backfillFavoriteChannelNumbers's kdoc. Ensures the
        // backfill runs exactly once per install rather than on every app start.
        val FAVORITE_NUMBERS_BACKFILLED = booleanPreferencesKey("favorite_numbers_backfilled")

        // Feature C: Bandwidth Budget Mode — WARN-ONLY, no bitrate/quality changes anywhere.
        // Per-provider (keyed by serverIndex, -1 = primary), mirroring BandwidthUsageEntity's own
        // per-provider granularity — see bandwidthCapGbKey/bandwidthWarnedKey below. 0/absent = no
        // cap set for that provider.
        fun bandwidthCapGbKey(serverIndex: Int) = intPreferencesKey("bandwidth_cap_gb_$serverIndex")
        // "bandwidth_warned_80_<serverIndex>_<yearMonth>" / "..._100_..." — true once that
        // threshold has already triggered a toast for that provider this month, so the caller
        // only ever warns once per threshold crossing instead of on every single check.
        fun bandwidthWarnedKey(serverIndex: Int, thresholdPercent: Int, yearMonth: String) =
            booleanPreferencesKey("bandwidth_warned_${thresholdPercent}_${serverIndex}_${yearMonth}")

        // Feature A: Auto-Generated VOD Trailers — default ON.
        val VOD_AUTO_PREVIEW_ENABLED = booleanPreferencesKey("vod_auto_preview_enabled")
        // Live-channel focus preview (LiveChannelPreviewPlayer) — default OFF, unlike VOD's
        // equivalent above. Every VOD preview reuses a stream the app is about to buffer/loop
        // cheaply; every live preview is a brand-new real connection to the provider, and
        // Xtream providers commonly cap concurrent connections per account — an unaware user
        // scanning through a long channel list could otherwise burn through that limit without
        // realizing why. Opt-in only.
        val LIVE_CHANNEL_PREVIEW_ENABLED = booleanPreferencesKey("live_channel_preview_enabled")
        val DATA_SAVER_ENABLED = booleanPreferencesKey("data_saver_enabled")
    }

    val favoriteNumbersBackfilled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.FAVORITE_NUMBERS_BACKFILLED] ?: false }
    suspend fun setFavoriteNumbersBackfilled(v: Boolean) = context.dataStore.edit { it[Keys.FAVORITE_NUMBERS_BACKFILLED] = v }

    val screensaverSettings: Flow<com.iptvapp.screensaver.ScreensaverSettings> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readScreensaverSettings)
        .distinctUntilChanged()
    suspend fun setScreensaverSettings(v: com.iptvapp.screensaver.ScreensaverSettings) =
        context.dataStore.edit { it[Keys.INTERACTIVE_SCREENSAVER] = v.toJson().toString() }

    val silentSelfUpdateEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSilentSelfUpdateEnabled)
    suspend fun setSilentSelfUpdateEnabled(v: Boolean) = context.dataStore.edit { it[Keys.SILENT_SELF_UPDATE_ENABLED] = v }

    val tunneledPlaybackEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readTunneledPlaybackEnabled)
    suspend fun setTunneledPlaybackEnabled(v: Boolean) = context.dataStore.edit { it[Keys.TUNNELED_PLAYBACK_ENABLED] = v }

    val dv7FallbackEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readDv7FallbackEnabled)
    suspend fun setDv7FallbackEnabled(v: Boolean) = context.dataStore.edit { it[Keys.DV7_FALLBACK_ENABLED] = v }

    // Off by default — most setups (phone speaker, TV's own speakers, or an actual connected
    // AVR) handle passthrough fine, and forcing PCM means losing surround sound on a device
    // that DID have a receiver. Only turn on if E-AC3/DTS streams produce no sound at all.
    val audioPassthroughFallbackEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readAudioPassthroughFallbackEnabled)
    suspend fun setAudioPassthroughFallbackEnabled(v: Boolean) = context.dataStore.edit { it[Keys.AUDIO_PASSTHROUGH_FALLBACK_ENABLED] = v }

    // On by default — auto-advancing to the next episode with a cancelable 10s countdown is
    // the expected behavior for a binge-watching feature; a user who dislikes it can turn it off.
    val autoplayNextEpisodeEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.AUTOPLAY_NEXT_EPISODE_ENABLED] ?: true }
    suspend fun setAutoplayNextEpisodeEnabled(v: Boolean) = context.dataStore.edit { it[Keys.AUTOPLAY_NEXT_EPISODE_ENABLED] = v }
    // Tuning a channel that keeps failing plays a more reliable copy of it instead (see
    // XtreamRepository.findMoreReliableCopy).
    val preferReliableCopy: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.PREFER_RELIABLE_COPY] ?: true }
    suspend fun setPreferReliableCopy(v: Boolean) = context.dataStore.edit { it[Keys.PREFER_RELIABLE_COPY] = v }

    // 0 = instant/off (every D-pad press switches immediately, the original behavior). A
    // non-zero value waits that many ms after the LAST press before actually resolving/loading
    // the new stream, so rapid-fire channel-up/down mashing settles on one final channel switch
    // instead of potentially firing several real network resolves/player reloads in a row.
    fun turboTuneNow(): String = PrefsSnapshot.read(context) { it[stringPreferencesKey("turbo_tune")] ?: "automatic" }
    val turboTune: Flow<String> = context.dataStore.data.map { it[stringPreferencesKey("turbo_tune")] ?: "automatic" }
    suspend fun setTurboTune(mode: String) = context.dataStore.edit { it[stringPreferencesKey("turbo_tune")] = mode }

    val channelZapDebounceMs: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.CHANNEL_ZAP_DEBOUNCE_MS] ?: 0 }
    suspend fun setChannelZapDebounceMs(ms: Int) = context.dataStore.edit { it[Keys.CHANNEL_ZAP_DEBOUNCE_MS] = ms }

    // Controls how fast/how long live playback backs off and keeps retrying on a stalled/dropped
    // connection — live never gives up entirely (unlike VOD, which stops after maxRetries and
    // tries a format fallback), it only ever changes how the backoff ramps and where it holds.
    // "normal" (default) preserves the original hardcoded behavior (2s steps, 30s ceiling) exactly.
    val liveReconnectSpeed: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.LIVE_RECONNECT_SPEED] ?: "normal" }
    suspend fun setLiveReconnectSpeed(speed: String) = context.dataStore.edit { it[Keys.LIVE_RECONNECT_SPEED] = speed }

    // Channel Tuning Engine (Settings): the four knobs above plus pre-warm, read and written as
    // one choice. Nothing new is stored, so the player keeps reading the knobs it always read.
    val tuningSettings: Flow<TuningSettings> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            TuningSettings(
                preWarmOnFocus = p[Keys.PRE_WARM_ON_FOCUS] ?: true,
                turboTune = p[stringPreferencesKey("turbo_tune")] ?: "automatic",
                liveReconnectSpeed = p[Keys.LIVE_RECONNECT_SPEED] ?: "normal",
                channelZapDebounceMs = p[Keys.CHANNEL_ZAP_DEBOUNCE_MS] ?: 0,
            )
        }
    /** The profile the saved knobs add up to; null when they were set by hand ("Custom"). */
    val tuningProfile: Flow<TuningProfile?> = tuningSettings.map { TuningProfile.matching(it) }
    suspend fun setTuningProfile(profile: TuningProfile) = context.dataStore.edit {
        val s = profile.settings
        it[Keys.PRE_WARM_ON_FOCUS] = s.preWarmOnFocus
        it[stringPreferencesKey("turbo_tune")] = s.turboTune
        it[Keys.LIVE_RECONNECT_SPEED] = s.liveReconnectSpeed
        it[Keys.CHANNEL_ZAP_DEBOUNCE_MS] = s.channelZapDebounceMs
    }

    // How many minutes before a program starts a "Remind Me" notification fires — previously
    // hardcoded to 0 (fired exactly at start time, so the notification read "X is starting now"
    // but the show had already begun by the time you saw it and switched channels).
    val reminderLeadMinutes: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[REMINDER_LEAD_MINUTES_KEY] ?: 5 }
    suspend fun setReminderLeadMinutes(minutes: Int) = context.dataStore.edit { it[REMINDER_LEAD_MINUTES_KEY] = minutes }

    // Global, applies to every server — not a per-server setting. Defaults on since slower/
    // less reliable IPTV providers are the norm here, and the bigger buffer directly trades
    // a few extra seconds of initial load for fewer mid-playback stalls/freezes.
    val extraBufferingEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readExtraBufferingEnabled)
    /** Pre-v8.59 callers and backups: true is On, false is Off. */
    suspend fun setExtraBufferingEnabled(v: Boolean) = setExtraBufferingMode(if (v) ExtraBuffering.ON else ExtraBuffering.OFF)
    val extraBufferingMode: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readExtraBufferingMode)
    /** The person's choice. The old boolean is kept in step for older readers. */
    suspend fun setExtraBufferingMode(mode: String) = context.dataStore.edit {
        val m = ExtraBuffering.resolve(mode, null)
        it[Keys.EXTRA_BUFFERING_MODE] = m
        it[Keys.EXTRA_BUFFERING_ENABLED] = ExtraBuffering.legacyFor(m)
    }
    val autoBackupFeed: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readAutoBackupFeed)
    suspend fun setAutoBackupFeed(v: Boolean) = context.dataStore.edit { it[Keys.AUTO_BACKUP_FEED] = v }
    val combineDuplicates: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readCombineDuplicates)
    suspend fun setCombineDuplicates(v: Boolean) = context.dataStore.edit { it[Keys.COMBINE_DUPLICATES] = v }

    // One Settings switch, "Switch to a backup stream on freeze", for both halves of the same
    // idea: tune a working copy of a failing channel (preferReliableCopy) and switch to one when
    // playback stalls (autoBackupFeed). Both keys stay, so older backups and the player still work.
    // On while either half is on (an older install or backup may have only one), so the switch
    // never reads Off while the player can still switch copies; turning it off stops both.
    val autoBackupStreamOnFreeze: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { autoBackupStreamOn(it[Keys.PREFER_RELIABLE_COPY] ?: true, readAutoBackupFeed(it)) }
    suspend fun setAutoBackupStreamOnFreeze(v: Boolean) = context.dataStore.edit {
        it[Keys.PREFER_RELIABLE_COPY] = v
        it[Keys.AUTO_BACKUP_FEED] = v
    }
    val smartChannelDisplay: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSmartChannelDisplay)
        .distinctUntilChanged()
    suspend fun setSmartChannelDisplay(v: Int) = context.dataStore.edit { it[Keys.SMART_CHANNEL_DISPLAY] = v }
    val smartAutoBackup: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSmartAutoBackup)
    suspend fun setSmartAutoBackup(v: Int) = context.dataStore.edit { it[Keys.SMART_AUTO_BACKUP] = v }
    val smartPreferHealthy: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSmartPreferHealthy)
    suspend fun setSmartPreferHealthy(v: Int) = context.dataStore.edit { it[Keys.SMART_PREFER_HEALTHY] = v }
    val sportsPreferredNetworks: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.SPORTS_PREFERRED_NETWORKS] ?: "" }
    suspend fun setSportsPreferredNetworks(v: String) = context.dataStore.edit { it[Keys.SPORTS_PREFERRED_NETWORKS] = v }
    /** The saved Home layout for TV ([tv]) or phone, or null before it has been customized. */
    fun homeLayoutJson(tv: Boolean): Flow<String?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[if (tv) Keys.HOME_LAYOUT_TV else Keys.HOME_LAYOUT_PHONE] }
    /** [homeLayoutJson] now, for a screen choosing what to show before its first frame. */
    fun homeLayoutJsonNow(tv: Boolean): String? = PrefsSnapshot.read(context) { it[if (tv) Keys.HOME_LAYOUT_TV else Keys.HOME_LAYOUT_PHONE] }
    /** A layout change made by hand, so the form factor's viewing persona becomes Custom. */
    suspend fun setHomeLayoutJson(tv: Boolean, json: String?) = context.dataStore.edit {
        val key = if (tv) Keys.HOME_LAYOUT_TV else Keys.HOME_LAYOUT_PHONE
        if (it[key] != json) it.remove(personaKey(tv))
        if (json == null) it.remove(key) else it[key] = json
    }
    private fun personaKey(tv: Boolean) = if (tv) Keys.HOME_PERSONA_TV else Keys.HOME_PERSONA_PHONE
    /** The viewing persona last applied on TV ([tv]) or phone; Custom until one is, and again after any change by hand. */
    fun viewingPersona(tv: Boolean): Flow<com.iptvapp.data.home.ViewingPersona> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { com.iptvapp.data.home.ViewingPersona.fromId(it[personaKey(tv)]) }
        .distinctUntilChanged()
    fun viewingPersonaNow(tv: Boolean): com.iptvapp.data.home.ViewingPersona =
        com.iptvapp.data.home.ViewingPersona.fromId(PrefsSnapshot.read(context) { it[personaKey(tv)] })
    /** Marks the settings as the viewer's own (Custom) without changing any of them. */
    suspend fun clearViewingPersona(tv: Boolean) = context.dataStore.edit { it.remove(personaKey(tv)) }
    /**
     * Saves everything a persona sets in one write, so Home never sees half of it: the layout,
     * and on a TV the sidebar and mini player ([sidebar] and [miniMode] null on a phone).
     */
    suspend fun applyViewingPersona(
        tv: Boolean,
        persona: com.iptvapp.data.home.ViewingPersona,
        layoutJson: String,
        sidebar: List<com.iptvapp.data.home.TvSidebar.SidebarItem>?,
        miniMode: String?,
    ) = context.dataStore.edit {
        it[if (tv) Keys.HOME_LAYOUT_TV else Keys.HOME_LAYOUT_PHONE] = layoutJson
        if (sidebar != null) it[Keys.TV_SIDEBAR_CONFIG] = com.iptvapp.data.home.TvSidebar.toJson(sidebar)
        if (miniMode != null) it[Keys.TV_HOME_MINI_PLAYER_MODE] = com.iptvapp.data.home.TvHomeMiniMode.of(miniMode).key
        if (persona == com.iptvapp.data.home.ViewingPersona.CUSTOM) it.remove(personaKey(tv)) else it[personaKey(tv)] = persona.id
    }
    /** The TV sidebar's order and Shown/Hidden (Customize Sidebar); MKTV's own order until it is changed. */
    val tvSidebarConfig: Flow<List<com.iptvapp.data.home.TvSidebar.SidebarItem>> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { com.iptvapp.data.home.TvSidebar.parse(it[Keys.TV_SIDEBAR_CONFIG]) }
        .distinctUntilChanged()
    /** [tvSidebarConfig] now, so the sidebar is in order before its first frame. */
    fun tvSidebarConfigNow(): List<com.iptvapp.data.home.TvSidebar.SidebarItem> =
        com.iptvapp.data.home.TvSidebar.parse(PrefsSnapshot.read(context) { it[Keys.TV_SIDEBAR_CONFIG] })
    /** Saves the sidebar; null puts MKTV's own order back. */
    suspend fun setTvSidebarConfig(items: List<com.iptvapp.data.home.TvSidebar.SidebarItem>?) = context.dataStore.edit {
        val json = items?.let { list -> com.iptvapp.data.home.TvSidebar.toJson(list) }
        // A change by hand: the TV's viewing persona becomes Custom.
        if (it[Keys.TV_SIDEBAR_CONFIG] != json) it.remove(Keys.HOME_PERSONA_TV)
        if (json == null) it.remove(Keys.TV_SIDEBAR_CONFIG) else it[Keys.TV_SIDEBAR_CONFIG] = json
    }
    /** Top Favorites (TopFavorites), shared by TV and phone, or null before the first one is added. */
    val topFavoritesJson: Flow<String?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.TOP_FAVORITES] }
    suspend fun setTopFavoritesJson(json: String) = context.dataStore.edit { it[Keys.TOP_FAVORITES] = json }
    val gameAlerts: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.GAME_ALERTS] ?: true }
    suspend fun setGameAlerts(v: Boolean) = context.dataStore.edit { it[Keys.GAME_ALERTS] = v }
    val liveScores: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.LIVE_SCORES] ?: true }
    suspend fun setLiveScores(v: Boolean) = context.dataStore.edit { it[Keys.LIVE_SCORES] = v }
    val mosaicLayouts: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.MOSAIC_LAYOUTS] ?: "" }
    suspend fun setMosaicLayouts(json: String) = context.dataStore.edit { it[Keys.MOSAIC_LAYOUTS] = json }
    val mosaicLastLayout: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.MOSAIC_LAST_LAYOUT] ?: "" }
    suspend fun setMosaicLastLayout(name: String) = context.dataStore.edit { it[Keys.MOSAIC_LAST_LAYOUT] = name }

    // Default 30 minutes. A low-storage device shortens the buffer at playback time and does not
    // rewrite this saved value. Off (0) leaves live playback exactly as it was.
    val timeshiftMinutes: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readTimeshiftMinutes)
    suspend fun setTimeshiftMinutes(v: Int) = context.dataStore.edit { it[Keys.TIMESHIFT_MINUTES] = normalizeTimeshiftMinutes(v) }

    private fun normalizeTimeshiftMinutes(value: Int): Int = when (value) {
        0, 15, 30, 60 -> value
        else -> 30
    }

    // Off until the viewer asks. Games follows the guide. All live uses the fast buffer on every channel.
    val frameRateMatch: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readFrameRateMatch)
    suspend fun setFrameRateMatch(v: Int) = context.dataStore.edit {
        it[Keys.FRAME_RATE_MATCH] = com.iptvapp.util.FrameRateMatch.normalize(v)
    }
    val seekPreviewPictures: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSeekPreviewPictures)
    suspend fun setSeekPreviewPictures(v: Boolean) = context.dataStore.edit { it[Keys.SEEK_PREVIEW_PICTURES] = v }
    val seekPreviewOneStream: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSeekPreviewOneStream)
    suspend fun setSeekPreviewOneStream(v: Boolean) = context.dataStore.edit { it[Keys.SEEK_PREVIEW_ONE_STREAM] = v }

    /** This device's thumbnail key salt, made the first time it is needed. */
    suspend fun seekPreviewSalt(): String {
        var salt = ""
        context.dataStore.edit { p ->
            salt = p[Keys.SEEK_PREVIEW_SALT] ?: java.util.UUID.randomUUID().toString().also { p[Keys.SEEK_PREVIEW_SALT] = it }
        }
        return salt
    }
    val sportsMode: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSportsMode)
    suspend fun setSportsMode(v: Int) = context.dataStore.edit {
        it[Keys.SPORTS_MODE] = com.iptvapp.util.SportsMode.normalizeSetting(v)
    }

    // Auto until the viewer picks Sports, Movie, or Standard. A TV without the profile keeps its picture.
    val pictureMode: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readPictureMode)
    suspend fun setPictureMode(v: Int) = context.dataStore.edit {
        it[Keys.PICTURE_MODE] = com.iptvapp.util.PictureMode.normalize(v)
    }

    /** Customize Home → Smart Rows: how the automatic rows fill (SmartRows), shared by TV and phone. */
    // Declared before smartRows: property initializers run in order.
    private val readSmartRows = { p: Preferences ->
        com.iptvapp.data.home.SmartRows.Settings(
            limit = com.iptvapp.data.home.SmartRows.normalizeLimit(p[Keys.SMART_ROW_LIMIT]),
            autoCollapseEmpty = p[Keys.AUTO_COLLAPSE_EMPTY_ROWS] ?: true,
            hideCompleted = p[Keys.CONTINUE_WATCHING_HIDE_COMPLETED] ?: true,
        )
    }
    val smartRows: Flow<com.iptvapp.data.home.SmartRows.Settings> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSmartRows)
        .distinctUntilChanged()
    fun smartRowsNow(): com.iptvapp.data.home.SmartRows.Settings = PrefsSnapshot.read(context, readSmartRows)
    /** Saves all three Smart Rows settings in one write. */
    suspend fun setSmartRows(s: com.iptvapp.data.home.SmartRows.Settings) = context.dataStore.edit {
        it[Keys.SMART_ROW_LIMIT] = com.iptvapp.data.home.SmartRows.normalizeLimit(s.limit)
        it[Keys.AUTO_COLLAPSE_EMPTY_ROWS] = s.autoCollapseEmpty
        it[Keys.CONTINUE_WATCHING_HIDE_COMPLETED] = s.hideCompleted
    }

    /** Home's card size (Customize Home → Card Density & Size): Standard until changed. TV and phone share it. */
    val cardDensity: Flow<com.iptvapp.data.home.CardDensity> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { com.iptvapp.data.home.CardDensity.fromId(it[Keys.CARD_DENSITY]) }
        .distinctUntilChanged()
    /** [cardDensity] now, so Home's first cards are already the right size. */
    fun cardDensityNow(): com.iptvapp.data.home.CardDensity =
        com.iptvapp.data.home.CardDensity.fromId(PrefsSnapshot.read(context) { it[Keys.CARD_DENSITY] })
    suspend fun setCardDensity(density: com.iptvapp.data.home.CardDensity) = context.dataStore.edit {
        it[Keys.CARD_DENSITY] = density.id
    }

    /**
     * Settings → Appearance → Base theme (AppBaseTheme), shared by TV and phone. Unset (a new
     * install or an update from before base themes) is OLED Pure Black whatever the old AMOLED
     * black checkbox said: on it was this look already, and the plain look off gave isn't one of
     * the three themes, so updating and installing start the same way.
     */
    val baseTheme: Flow<com.iptvapp.data.theme.AppBaseTheme> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { readBaseTheme(it) }
        .distinctUntilChanged()
    /** [baseTheme] now, so a screen opens already in its theme. */
    fun baseThemeNow(): com.iptvapp.data.theme.AppBaseTheme = PrefsSnapshot.read(context) { readBaseTheme(it) }
    private fun readBaseTheme(p: Preferences) = com.iptvapp.data.theme.AppBaseTheme.shown(p[Keys.BASE_THEME], readInterfaceMode(p))

    private fun readInterfaceMode(p: Preferences) = com.iptvapp.data.theme.InterfaceMode.fromId(p[Keys.INTERFACE_MODE])
    /** Classic or Cinematic, for the profile in now. Classic until someone changes it. */
    val interfaceMode: Flow<com.iptvapp.data.theme.InterfaceMode> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { readInterfaceMode(it) }
        .distinctUntilChanged()
    fun interfaceModeNow(): com.iptvapp.data.theme.InterfaceMode = PrefsSnapshot.read(context) { readInterfaceMode(it) }
    /** How screens are built with [settings] now: open ones built differently rebuild when they come back. */
    fun screenSignature(settings: com.iptvapp.data.accessibility.AccessibilitySettings): String =
        settings.screenSignature + ":" + interfaceModeNow().id
    suspend fun setInterfaceMode(mode: com.iptvapp.data.theme.InterfaceMode) = context.dataStore.edit { it[Keys.INTERFACE_MODE] = mode.id }

    /**
     * The look, for a backup. The theme and accent of a profile that never chose any follow the
     * interface: those are saved as Classic's (what older builds read) and marked as not chosen, so a
     * restore doesn't turn Cinematic's own colours into a choice.
     */
    suspend fun putLook(json: org.json.JSONObject) {
        val p = context.dataStore.data.first()
        val theme = com.iptvapp.data.theme.AppBaseTheme.fromId(p[Keys.BASE_THEME])
        val classicTheme = com.iptvapp.data.theme.AppBaseTheme.shown(p[Keys.BASE_THEME], com.iptvapp.data.theme.InterfaceMode.CLASSIC)
        json.put("interfaceMode", readInterfaceMode(p).id)
        json.put("accentColor", p[Keys.ACCENT_COLOR] ?: com.iptvapp.data.theme.InterfaceMode.CLASSIC.defaultAccent)
        json.put("accentColorEnd", p[Keys.ACCENT_COLOR_END] ?: "")
        json.put("baseTheme", theme.id)
        if (p[Keys.ACCENT_COLOR] == null) json.put("accentNotChosen", true)
        if (p[Keys.BASE_THEME] == null) json.put("themeNotChosen", true)
        // Older builds read only this: on for OLED Pure Black, the closest they have.
        json.put("amoledBlack", classicTheme == com.iptvapp.data.theme.AppBaseTheme.OLED_BLACK)
    }

    /** Puts back what [putLook] saved, from this build's backups and older ones. */
    suspend fun restoreLook(json: org.json.JSONObject) = context.dataStore.edit { p ->
        if (json.has("interfaceMode")) p[Keys.INTERFACE_MODE] = com.iptvapp.data.theme.InterfaceMode.fromId(json.optString("interfaceMode")).id
        json.optString("accentColor", "").takeIf { it.isNotEmpty() }?.let {
            if (json.optBoolean("accentNotChosen", false)) p.remove(Keys.ACCENT_COLOR) else p[Keys.ACCENT_COLOR] = it
            p[Keys.ACCENT_COLOR_END] = json.optString("accentColorEnd", "")
        }
        when {
            json.optBoolean("themeNotChosen", false) -> p.remove(Keys.BASE_THEME)
            json.has("baseTheme") -> p[Keys.BASE_THEME] = com.iptvapp.data.theme.AppBaseTheme.fromId(json.optString("baseTheme")).id
            // A backup from before base themes: AMOLED black on is OLED Pure Black. Off leaves the
            // theme as it is (off was the plain default, which no longer exists as its own look).
            json.optBoolean("amoledBlack", false) -> p[Keys.BASE_THEME] = com.iptvapp.data.theme.AppBaseTheme.OLED_BLACK.id
        }
    }
    suspend fun setBaseTheme(theme: com.iptvapp.data.theme.AppBaseTheme) = context.dataStore.edit {
        it[Keys.BASE_THEME] = theme.id
    }

    private fun readAccessibility(p: Preferences) = com.iptvapp.data.accessibility.AccessibilitySettings.resolve(
        p[Keys.SENIOR_MODE], p[Keys.UI_FONT_SCALE], p[Keys.EXTENDED_OSD_TIMEOUT], p[Keys.HIGH_CONTRAST_FOCUS]
    )

    /** Settings → Accessibility (High-Visibility / Senior Mode and its parts). Off until changed. */
    val accessibility: Flow<com.iptvapp.data.accessibility.AccessibilitySettings> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { readAccessibility(it) }
        .distinctUntilChanged()
    /** [accessibility] now: read as a screen is built, before its first frame. */
    fun accessibilityNow(): com.iptvapp.data.accessibility.AccessibilitySettings =
        PrefsSnapshot.read(context) { readAccessibility(it) }
    fun seniorModeEnabledNow(): Boolean = accessibilityNow().seniorMode
    fun uiFontScaleNow(): Float = accessibilityNow().textSize.scale
    fun extendedOsdTimeoutNow(): Boolean = accessibilityNow().extendedOsd
    fun highContrastFocusNow(): Boolean = accessibilityNow().highContrastFocus

    /**
     * The master switch, in one write. On: text Extra Large, longer banners, bold focus and
     * Expanded cards, remembering the card size it replaced. Off: all back to standard and the
     * cards to that remembered size (Standard if there is none).
     */
    suspend fun setSeniorMode(enabled: Boolean) = context.dataStore.edit {
        val target = if (enabled) com.iptvapp.data.accessibility.AccessibilitySettings.SENIOR
        else com.iptvapp.data.accessibility.AccessibilitySettings.STANDARD
        val wasOn = it[Keys.SENIOR_MODE] == true
        it[Keys.SENIOR_MODE] = enabled
        it[Keys.UI_FONT_SCALE] = target.textSize.scale
        it[Keys.EXTENDED_OSD_TIMEOUT] = target.extendedOsd
        it[Keys.HIGH_CONTRAST_FOCUS] = target.highContrastFocus
        if (enabled) {
            // Turning it on while already on keeps the size from before the first time.
            if (!wasOn) it[Keys.SENIOR_PREV_CARD_DENSITY] = com.iptvapp.data.home.CardDensity.fromId(it[Keys.CARD_DENSITY]).id
            it[Keys.CARD_DENSITY] = com.iptvapp.data.home.CardDensity.EXPANDED.id
        } else if (wasOn) {
            it[Keys.CARD_DENSITY] = com.iptvapp.data.home.CardDensity.fromId(it[Keys.SENIOR_PREV_CARD_DENSITY]).id
            it.remove(Keys.SENIOR_PREV_CARD_DENSITY)
        }
    }
    /** The card size Senior Mode will put back when switched off (null: none remembered). */
    suspend fun seniorPrevCardDensityId(): String? =
        context.dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()[Keys.SENIOR_PREV_CARD_DENSITY]

    /**
     * All four as given, and the card size to put back when Senior Mode goes off (a restore).
     * The current card size is left alone.
     */
    suspend fun setAccessibility(s: com.iptvapp.data.accessibility.AccessibilitySettings, prevCardDensityId: String? = null) = context.dataStore.edit {
        it[Keys.SENIOR_MODE] = s.seniorMode
        it[Keys.UI_FONT_SCALE] = s.textSize.scale
        it[Keys.EXTENDED_OSD_TIMEOUT] = s.extendedOsd
        it[Keys.HIGH_CONTRAST_FOCUS] = s.highContrastFocus
        if (s.seniorMode && prevCardDensityId != null) it[Keys.SENIOR_PREV_CARD_DENSITY] = com.iptvapp.data.home.CardDensity.fromId(prevCardDensityId).id
        else it.remove(Keys.SENIOR_PREV_CARD_DENSITY)
    }
    suspend fun setUiFontScale(level: com.iptvapp.data.accessibility.TextSizeLevel) = context.dataStore.edit {
        it[Keys.UI_FONT_SCALE] = level.scale
    }
    suspend fun setExtendedOsdTimeout(enabled: Boolean) = context.dataStore.edit {
        it[Keys.EXTENDED_OSD_TIMEOUT] = enabled
    }
    suspend fun setHighContrastFocus(enabled: Boolean) = context.dataStore.edit {
        it[Keys.HIGH_CONTRAST_FOCUS] = enabled
    }

    // ── Viewing profiles (ProfileStore / ProfileSwitcher own the rules) ───────────────────────
    val profilesJson: Flow<String?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.PROFILES_JSON] }
        .distinctUntilChanged()
    fun profilesJsonNow(): String? = PrefsSnapshot.read(context) { it[Keys.PROFILES_JSON] }
    suspend fun setProfilesJson(json: String) = context.dataStore.edit { it[Keys.PROFILES_JSON] = json }

    val activeProfileId: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.ACTIVE_PROFILE_ID] ?: com.iptvapp.data.profile.Profile.PRIMARY_ID }
        .distinctUntilChanged()
    fun activeProfileIdNow(): String =
        PrefsSnapshot.read(context) { it[Keys.ACTIVE_PROFILE_ID] } ?: com.iptvapp.data.profile.Profile.PRIMARY_ID

    /** The profile now active is a Kids profile: adult categories and Settings are hidden. */
    val kidsSafeMode: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.ACTIVE_PROFILE_KIDS] ?: false }
        .distinctUntilChanged()
    fun kidsSafeModeNow(): Boolean = PrefsSnapshot.read(context) { it[Keys.ACTIVE_PROFILE_KIDS] } ?: false
    /** The active profile was made, or stopped being, a Kids profile in its editor. */
    suspend fun setActiveProfileKids(kids: Boolean) = context.dataStore.edit { it[Keys.ACTIVE_PROFILE_KIDS] = kids }

    /** "Who's watching?" at start: null = not chosen (ask once there are two or more profiles). */
    val askProfileOnStart: Flow<Boolean?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.ASK_PROFILE_ON_START] }
        .distinctUntilChanged()
    suspend fun setAskProfileOnStart(ask: Boolean) = context.dataStore.edit { it[Keys.ASK_PROFILE_ON_START] = ask }

    /** One write: [activeId] and its Kids flag, the profile settings to remove and those to set. */
    internal suspend fun switchProfilePrefs(
        activeId: String,
        kids: Boolean,
        removeNames: Set<String>,
        apply: (androidx.datastore.preferences.core.MutablePreferences) -> Unit,
    ) = context.dataStore.edit { p ->
        p.asMap().keys.filter { it.name in removeNames }.forEach { p.remove(it) }
        apply(p)
        p[Keys.ACTIVE_PROFILE_ID] = activeId
        p[Keys.ACTIVE_PROFILE_KIDS] = kids
    }

    /** One write of settings by name: Easy Transfer's allowlisted keys only (SetupSettings). */
    internal suspend fun editRaw(change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit { change(it) }
    }

    /** Every saved setting, for a profile's snapshot (ProfileSwitcher keeps only its own keys). */
    internal suspend fun allPrefs(): Preferences =
        context.dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()

    /** Settings → Channel Numbers → Numbering (LcnMode): Custom first until changed. */
    val lcnMode: Flow<com.iptvapp.data.channel.LcnMode> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { com.iptvapp.data.channel.LcnMode.fromId(it[Keys.LCN_MODE]) }
        .distinctUntilChanged()
    fun lcnModeNow(): com.iptvapp.data.channel.LcnMode =
        com.iptvapp.data.channel.LcnMode.fromId(PrefsSnapshot.read(context) { it[Keys.LCN_MODE] })
    suspend fun setLcnMode(mode: com.iptvapp.data.channel.LcnMode) = context.dataStore.edit { it[Keys.LCN_MODE] = mode.id }

    /** Settings → Channel Numbers → Tune by number in the player. On until changed. */
    val directNumberTuning: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.DIRECT_NUMBER_TUNING] ?: true }
        .distinctUntilChanged()
    fun directNumberTuningEnabledNow(): Boolean = PrefsSnapshot.read(context) { it[Keys.DIRECT_NUMBER_TUNING] ?: true }
    suspend fun setDirectNumberTuning(enabled: Boolean) = context.dataStore.edit { it[Keys.DIRECT_NUMBER_TUNING] = enabled }

    /** TV Home's mini player (Customize Home → Home Mini Player Display): "hero" until changed. */
    val tvHomeMiniPlayerMode: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readTvHomeMiniPlayerMode)
        .distinctUntilChanged()
    suspend fun setTvHomeMiniPlayerMode(mode: String) {
        context.dataStore.edit {
            val key = com.iptvapp.data.home.TvHomeMiniMode.of(mode).key
            // A change by hand: the TV's viewing persona becomes Custom.
            if (readTvHomeMiniPlayerMode(it) != key) it.remove(Keys.HOME_PERSONA_TV)
            it[Keys.TV_HOME_MINI_PLAYER_MODE] = key
        }
    }

    val sportsScoreOverlay: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSportsScoreOverlay)
    suspend fun setSportsScoreOverlay(v: Boolean) = context.dataStore.edit { it[Keys.SPORTS_SCORE_OVERLAY] = v }

    val favoriteTeams: Flow<String> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readFavoriteTeams)
    suspend fun setFavoriteTeams(v: String) = context.dataStore.edit {
        it[Keys.FAVORITE_TEAMS] = com.iptvapp.util.SportsMode.normalizeStoredTeams(v)
    }

    data class SubtitleStyle(
        val sizeScale: Float,
        val verticalOffsetDp: Int,
        val bold: Boolean,
        val textColor: Int,
        val backgroundColor: Int,
        val outlineEnabled: Boolean,
        val outlineColor: Int
    )

    val subtitleStyle: Flow<SubtitleStyle> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            SubtitleStyle(
                sizeScale = p[Keys.SUBTITLE_SIZE_SCALE] ?: 1.0f,
                verticalOffsetDp = p[Keys.SUBTITLE_VERTICAL_OFFSET_DP] ?: 0,
                bold = p[Keys.SUBTITLE_BOLD] ?: false,
                textColor = p[Keys.SUBTITLE_TEXT_COLOR] ?: 0xFFFFFFFF.toInt(),
                backgroundColor = p[Keys.SUBTITLE_BACKGROUND_COLOR] ?: 0x00000000,
                outlineEnabled = p[Keys.SUBTITLE_OUTLINE_ENABLED] ?: true,
                outlineColor = p[Keys.SUBTITLE_OUTLINE_COLOR] ?: 0xFF000000.toInt()
            )
        }

    suspend fun setSubtitleSizeScale(v: Float) = context.dataStore.edit { it[Keys.SUBTITLE_SIZE_SCALE] = v }
    suspend fun setSubtitleVerticalOffsetDp(v: Int) = context.dataStore.edit { it[Keys.SUBTITLE_VERTICAL_OFFSET_DP] = v }
    suspend fun setSubtitleBold(v: Boolean) = context.dataStore.edit { it[Keys.SUBTITLE_BOLD] = v }
    suspend fun setSubtitleTextColor(v: Int) = context.dataStore.edit { it[Keys.SUBTITLE_TEXT_COLOR] = v }
    suspend fun setSubtitleBackgroundColor(v: Int) = context.dataStore.edit { it[Keys.SUBTITLE_BACKGROUND_COLOR] = v }
    suspend fun setSubtitleOutlineEnabled(v: Boolean) = context.dataStore.edit { it[Keys.SUBTITLE_OUTLINE_ENABLED] = v }
    suspend fun setSubtitleOutlineColor(v: Int) = context.dataStore.edit { it[Keys.SUBTITLE_OUTLINE_COLOR] = v }

    // Subtitles used to require picking a track manually every single session (never
    // persisted, never auto-selected) — default true so whatever track is available just
    // shows up on its own, with the existing CC dialog's "Off" option now actually sticking.
    val subtitlesEnabled: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(readSubtitlesEnabled)
    suspend fun setSubtitlesEnabled(v: Boolean) = context.dataStore.edit { it[Keys.SUBTITLES_ENABLED] = v }

    val traktAccessToken: Flow<String?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.TRAKT_ACCESS_TOKEN] }

    val traktConnected: Flow<Boolean> = traktAccessToken.map { !it.isNullOrBlank() }

    suspend fun traktAccessTokenBlocking(): String? = traktAccessToken.first()

    suspend fun saveTraktTokens(accessToken: String, refreshToken: String, expiresAt: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TRAKT_ACCESS_TOKEN] = accessToken
            prefs[Keys.TRAKT_REFRESH_TOKEN] = refreshToken
            prefs[Keys.TRAKT_TOKEN_EXPIRES_AT] = expiresAt
        }
    }

    suspend fun getTraktRefreshToken(): String? =
        context.dataStore.data.map { it[Keys.TRAKT_REFRESH_TOKEN] }.first()

    suspend fun getTraktTokenExpiresAt(): Long =
        context.dataStore.data.map { it[Keys.TRAKT_TOKEN_EXPIRES_AT] ?: 0L }.first()

    suspend fun clearTraktTokens() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.TRAKT_ACCESS_TOKEN)
            prefs.remove(Keys.TRAKT_REFRESH_TOKEN)
            prefs.remove(Keys.TRAKT_TOKEN_EXPIRES_AT)
        }
    }

    val amoledBlack: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it[Keys.AMOLED_BLACK] ?: false }

    suspend fun setAmoledBlack(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AMOLED_BLACK] = enabled }
    }

    /** Fires on every saved change (Family Support re-reads the logins it hides). */
    val anyChange: Flow<Unit> = context.dataStore.data.map { }

    val credentials: Flow<ServerCredentials> = context.dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            ServerCredentials(
                serverUrl = prefs[Keys.SERVER_URL] ?: "",
                username = prefs[Keys.USERNAME] ?: "",
                password = prefs[Keys.PASSWORD] ?: "",
                isLoggedIn = prefs[Keys.IS_LOGGED_IN] ?: false
            )
        }

    val preferredFormat: Flow<String> = context.dataStore.data
        .map { it[Keys.PREFERRED_FORMAT] ?: "m3u8" }

    val preferredAudioLanguage: Flow<String> = context.dataStore.data
        .map(readPreferredAudioLanguage)

    val preferredSubtitleLanguage: Flow<String> = context.dataStore.data
        .map(readPreferredSubtitleLanguage)

    val opensubtitlesApiKey: Flow<String> = context.dataStore.data
        .map { it[Keys.OPENSUBTITLES_API_KEY] ?: "" }
    val opensubtitlesUsername: Flow<String> = context.dataStore.data
        .map { it[Keys.OPENSUBTITLES_USERNAME] ?: "" }
    val opensubtitlesPassword: Flow<String> = context.dataStore.data
        .map { it[Keys.OPENSUBTITLES_PASSWORD] ?: "" }

    suspend fun setOpenSubtitlesAccount(apiKey: String, username: String, password: String) {
        context.dataStore.edit {
            it[Keys.OPENSUBTITLES_API_KEY] = apiKey.trim()
            it[Keys.OPENSUBTITLES_USERNAME] = username.trim()
            it[Keys.OPENSUBTITLES_PASSWORD] = password
        }
    }

    val recordingFolderName: Flow<String> = context.dataStore.data
        .map { it[Keys.RECORDING_FOLDER_NAME] ?: "MKTV" }

    val recordingSize: Flow<String> = context.dataStore.data
        .map { it[Keys.RECORDING_SIZE] ?: "compact" }

    val autoDeleteRecordingsDays: Flow<Int> = context.dataStore.data
        .map { it[Keys.AUTO_DELETE_RECORDINGS_DAYS] ?: 0 }
    val autoClearContinueWatchingDays: Flow<Int> = context.dataStore.data
        .map { it[Keys.AUTO_CLEAR_CONTINUE_WATCHING_DAYS] ?: 0 }
    val crashReportingEnabled: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.CRASH_REPORTING_ENABLED] ?: true }

    val epgUrl: Flow<String> = context.dataStore.data
        .map { it[Keys.EPG_URL] ?: "" }

    val lastEpgRefreshTime: Flow<Long> = context.dataStore.data
        .map { it[Keys.LAST_EPG_REFRESH_TIME] ?: 0L }

    val epgAutoRefreshHours: Flow<Int> = context.dataStore.data
        .map { it[Keys.EPG_AUTO_REFRESH_HOURS] ?: 0 }

    val epgRefreshMissingOnly: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.EPG_REFRESH_MISSING_ONLY] ?: false }

    val usaOnlyChannels: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.USA_ONLY_CHANNELS] ?: true }

    val communityHealthSharingEnabled: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.COMMUNITY_HEALTH_SHARING_ENABLED] ?: false }
    suspend fun setCommunityHealthSharingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.COMMUNITY_HEALTH_SHARING_ENABLED] = enabled }
    }

    val favoriteOtherGenreLabel: Flow<String> = context.dataStore.data
        .map { it[Keys.FAVORITE_OTHER_GENRE_LABEL] ?: "Other" }
    suspend fun setFavoriteOtherGenreLabel(label: String) =
        context.dataStore.edit { it[Keys.FAVORITE_OTHER_GENRE_LABEL] = label }

    // Experimental — off by default since it depends entirely on the provider actually
    // tagging category names with an "EN" language prefix, which isn't guaranteed.
    val englishOnlyMovies: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.ENGLISH_ONLY_MOVIES] ?: false }
    suspend fun setEnglishOnlyMovies(v: Boolean) = context.dataStore.edit { it[Keys.ENGLISH_ONLY_MOVIES] = v }

    /** Groups in the order the provider sends them; off, A to Z. */
    val providerGroupOrder: Flow<Boolean> = context.dataStore.data.map { it[Keys.PROVIDER_GROUP_ORDER] ?: false }
    suspend fun setProviderGroupOrder(v: Boolean) = context.dataStore.edit { it[Keys.PROVIDER_GROUP_ORDER] = v }

    /** The order a login's "live", "vod" or "series" groups came in, kept beside the database, which has none. */
    fun saveGroupOrder(credentials: ServerCredentials, kind: String, groups: List<com.iptvapp.data.api.Category>) {
        val stored = context.getSharedPreferences("group_order", 0)
        val key = launcherMissingKey(credentials, kind); val text = groups.joinToString("\n") { it.categoryId }
        // Whose each group is, when the server says so of any.
        val own = com.iptvapp.data.repository.GroupHeadings.SERVERS_OWN
        val from = if (groups.none { it.provider != null }) null
            else groups.joinToString("\n") { g -> g.provider.let { listOf(g.categoryId, it?.source.orEmpty(), it?.name ?: own).joinToString("\t") } }
        if (groups.isEmpty() || (stored.getString(key, null) == text && stored.getString("$key:from", null) == from)) return
        stored.edit().putString(key, text).putString("$key:from", from).apply()
        groupOrderChanged.value++
    }
    /** Group id to its provider; empty when the server doesn't say. */
    fun groupProviders(credentials: ServerCredentials, kind: String): Map<String, com.iptvapp.data.repository.GroupHeadings.From> =
        context.getSharedPreferences("group_order", 0).getString(launcherMissingKey(credentials, kind) + ":from", null)
            ?.split("\n")?.map { it.split("\t", limit = 3) }?.filter { it.size == 3 }
            ?.associate { (id, source, name) -> id to com.iptvapp.data.repository.GroupHeadings.From(source, name) }.orEmpty()
    /** The group list's names, kept for an extra provider whose movies or series load one group at a time. */
    fun saveGroupNames(credentials: ServerCredentials, kind: String, groups: List<com.iptvapp.data.api.Category>) {
        val stored = context.getSharedPreferences("group_order", 0)
        val key = launcherMissingKey(credentials, kind) + ":names"
        val text = groups.joinToString("\n") { g -> g.categoryId + "\t" + (g.categoryName as String?).orEmpty().replace('\n', ' ') }
        if (stored.getString(key, null).orEmpty() == text) return
        // No groups any more: none are listed.
        stored.edit().putString(key, text.ifEmpty { null }).apply()
        groupOrderChanged.value++
    }
    /** Group id to its name, in the server's order. */
    fun groupNames(credentials: ServerCredentials, kind: String): Map<String, String> =
        context.getSharedPreferences("group_order", 0).getString(launcherMissingKey(credentials, kind) + ":names", null)
            ?.split("\n")?.associate { it.substringBefore('\t') to it.substringAfter('\t', "") }.orEmpty()

    /** How many titles each group has, when the server says so (Roost). */
    fun saveGroupTitles(credentials: ServerCredentials, kind: String, titles: Map<String, Int>) {
        val stored = context.getSharedPreferences("group_order", 0)
        val key = launcherMissingKey(credentials, kind) + ":titles"
        val text = titles.entries.joinToString("\n") { it.key + "\t" + it.value }
        if (stored.getString(key, null).orEmpty() == text) return
        stored.edit().putString(key, text.ifEmpty { null }).apply()
        groupOrderChanged.value++
    }
    fun groupTitles(credentials: ServerCredentials, kind: String): Map<String, Int> =
        context.getSharedPreferences("group_order", 0).getString(launcherMissingKey(credentials, kind) + ":titles", null)
            ?.split("\n")?.mapNotNull { line -> line.substringAfter('\t', "").toIntOrNull()?.let { line.substringBefore('\t') to it } }?.toMap().orEmpty()

    /** Settings, Roost: movies and series from Roost load when their group is opened. This device's own choice. */
    var roostByGroup: Boolean
        get() = context.getSharedPreferences("roost_library", 0).getBoolean("by_group", true)
        set(value) {
            context.getSharedPreferences("roost_library", 0).edit().putBoolean("by_group", value).apply()
            groupOrderChanged.value++
        }
    /** Settings, Roost: Movie Channels play from Roost when it is an extra provider. This device's own choice. */
    var movieChannelsFromRoost: Boolean
        get() = context.getSharedPreferences("roost_library", 0).getBoolean("movie_channels", true)
        set(value) { context.getSharedPreferences("roost_library", 0).edit().putBoolean("movie_channels", value).apply() }

    /** When Movie Channels last loaded each Roost group, by a key that holds no login. */
    private val roostGroupTimes get() = context.getSharedPreferences("roost_library_groups", 0)
    fun roostGroupLoadedAt(key: String): Long = roostGroupTimes.getLong(key, 0L)
    fun setRoostGroupLoadedAt(key: String, at: Long) { roostGroupTimes.edit().putLong(key, at).apply() }
    /** Forgets groups and logins that are gone. */
    fun dropRoostGroupsBefore(at: Long, keep: Set<String>) {
        val old = roostGroupTimes.all.filter { (k, v) -> k !in keep && (v as? Long ?: 0L) < at }.keys
        if (old.isNotEmpty()) roostGroupTimes.edit().apply { old.forEach { remove(it) } }.apply()
    }

    /** Whether this login's movies and series load one group at a time: the switch is on, and it is a Roost server. */
    fun loadsByGroup(credentials: ServerCredentials): Boolean = roostByGroup && isRoost(credentials)
    fun isRoost(credentials: ServerCredentials): Boolean {
        if (credentials.serverUrl.isBlank()) return false
        if (com.iptvapp.data.roost.ServerRoutes.routeFor(credentials.serverUrl) != null) return true
        val stored = context.getSharedPreferences("group_order", 0)
        return listOf("live", "vod", "series").any { stored.contains(launcherMissingKey(credentials, it) + ":from") }
    }
    fun groupOrder(credentials: ServerCredentials, kind: String): List<String> =
        context.getSharedPreferences("group_order", 0).getString(launcherMissingKey(credentials, kind), null)?.split("\n").orEmpty()
    val groupOrderChanged = kotlinx.coroutines.flow.MutableStateFlow(0)

    val favoriteLiveCategoryIds: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.FAVORITE_LIVE_CATEGORY_IDS] ?: emptySet() }

    val favoriteMergedCategoryIds: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.FAVORITE_MERGED_CATEGORY_IDS] ?: emptySet() }

    suspend fun saveCredentials(serverUrl: String, username: String, password: String) {
        context.dataStore.edit { prefs ->
            val oldAccount = accountIdentity(prefs[Keys.SERVER_URL] ?: "", prefs[Keys.USERNAME] ?: "")
            val newAccount = accountIdentity(serverUrl, username)
            if (oldAccount != newAccount) {
                val stored = prefs[Keys.CHANNEL_AUDIO_DELAY_MS] ?: ""
                val dropped = com.iptvapp.util.ChannelAudioDelay.dropServer(stored, -1)
                if (dropped != stored) prefs[Keys.CHANNEL_AUDIO_DELAY_MS] = dropped
                val sync = prefs[Keys.PLAYBACK_SYNC] ?: ""
                val syncDropped = com.iptvapp.util.PlaybackSync.dropServer(sync, -1)
                if (syncDropped != sync) prefs[Keys.PLAYBACK_SYNC] = syncDropped
                com.iptvapp.util.PlaybackSync.session.clear()
                // Home rows someone made: the old account's channels and categories are not this one's.
                for (key in listOf(Keys.HOME_LAYOUT_TV, Keys.HOME_LAYOUT_PHONE)) {
                    val layout = prefs[key]
                    val next = com.iptvapp.data.home.HomeLayout.reindexJson(layout, null, primaryChanged = true)
                    if (next != null && next != layout) prefs[key] = next
                }
                val top = prefs[Keys.TOP_FAVORITES]
                val topNext = com.iptvapp.data.home.TopFavorites.reindexJson(top, null, primaryChanged = true)
                if (topNext != null && topNext != top) prefs[Keys.TOP_FAVORITES] = topNext
                val recent = prefs[Keys.RECENT_CHANNELS]
                val recentNext = com.iptvapp.util.RecentChannels.reindexJson(recent, null, primaryChanged = true)
                if (recentNext != null && recentNext != recent) prefs[Keys.RECENT_CHANNELS] = recentNext
            }
            prefs[Keys.SERVER_URL] = serverUrl
            prefs[Keys.USERNAME] = username
            prefs[Keys.PASSWORD] = password
            prefs[Keys.IS_LOGGED_IN] = true
        }
    }

    suspend fun clearCredentials() {
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = ""
            prefs[Keys.USERNAME] = ""
            prefs[Keys.PASSWORD] = ""
            prefs[Keys.IS_LOGGED_IN] = false
        }
    }

    suspend fun setPreferredFormat(format: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PREFERRED_FORMAT] = format
        }
    }

    suspend fun setPreferredAudioLanguage(code: String) {
        context.dataStore.edit { prefs -> prefs[Keys.PREFERRED_AUDIO_LANGUAGE] = code }
    }

    suspend fun setPreferredSubtitleLanguage(code: String) {
        context.dataStore.edit { prefs -> prefs[Keys.PREFERRED_SUBTITLE_LANGUAGE] = code }
    }

    suspend fun setRecordingFolderName(name: String) {
        context.dataStore.edit { prefs -> prefs[Keys.RECORDING_FOLDER_NAME] = name }
    }

    suspend fun setRecordingSize(size: String) {
        context.dataStore.edit { prefs -> prefs[Keys.RECORDING_SIZE] = size }
    }

    suspend fun setAutoDeleteRecordingsDays(days: Int) {
        context.dataStore.edit { prefs -> prefs[Keys.AUTO_DELETE_RECORDINGS_DAYS] = days }
    }

    suspend fun setAutoClearContinueWatchingDays(days: Int) {
        context.dataStore.edit { prefs -> prefs[Keys.AUTO_CLEAR_CONTINUE_WATCHING_DAYS] = days }
    }

    suspend fun setCrashReportingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.CRASH_REPORTING_ENABLED] = enabled }
    }

    suspend fun setEpgUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.EPG_URL] = url
        }
    }

    suspend fun getEpgUrls(): List<String> {
        val data = context.dataStore.data.first()
        val json = data[Keys.EPG_URLS] ?: "[]"
        val arr = org.json.JSONArray(json)
        val urls = (0 until arr.length()).map { arr.getString(it) }.toMutableList()
        if (urls.isEmpty()) {
            val primary = data[Keys.EPG_URL] ?: ""
            if (primary.isNotEmpty()) urls.add(primary)
        }
        return urls
    }

    // Show alerts: words or titles to watch the guide for (see util/ShowAlerts). JSON array.
    suspend fun getShowAlertKeywords(): List<String> {
        val arr = org.json.JSONArray(context.dataStore.data.first()[Keys.SHOW_ALERT_KEYWORDS] ?: "[]")
        return (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
    }

    suspend fun setShowAlertKeywords(keywords: List<String>) {
        val arr = org.json.JSONArray()
        keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.forEach { arr.put(it) }
        context.dataStore.edit { it[Keys.SHOW_ALERT_KEYWORDS] = arr.toString() }
    }

    suspend fun saveEpgUrls(urls: List<String>) {
        val arr = org.json.JSONArray()
        urls.forEach { arr.put(it) }
        context.dataStore.edit {
            it[Keys.EPG_URLS] = arr.toString()
            it[Keys.EPG_URL] = urls.firstOrNull() ?: ""
        }
    }

    suspend fun setLastEpgRefreshTime(timeMillis: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_EPG_REFRESH_TIME] = timeMillis
        }
    }

    suspend fun setEpgAutoRefreshHours(hours: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.EPG_AUTO_REFRESH_HOURS] = hours
        }
    }

    suspend fun setEpgRefreshMissingOnly(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.EPG_REFRESH_MISSING_ONLY] = enabled
        }
    }

    suspend fun listsUsaOnlyPrimary(): String = context.dataStore.data.first()[Keys.LISTS_USA_ONLY_PRIMARY] ?: ""
    suspend fun setListsUsaOnlyPrimary(tag: String) = context.dataStore.edit { it[Keys.LISTS_USA_ONLY_PRIMARY] = tag }
    suspend fun listsUsaOnlyMerged(): String = context.dataStore.data.first()[Keys.LISTS_USA_ONLY_MERGED] ?: ""
    suspend fun setListsUsaOnlyMerged(tag: String) = context.dataStore.edit { it[Keys.LISTS_USA_ONLY_MERGED] = tag }

    suspend fun setUsaOnlyChannels(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.USA_ONLY_CHANNELS] = enabled
        }
    }

        val showMovies: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_MOVIES] ?: true }
    val showSeries: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_SERIES] ?: true }
    fun showMoviesNow(): Boolean = PrefsSnapshot.read(context) { it[Keys.SHOW_MOVIES] } ?: true
    fun showSeriesNow(): Boolean = PrefsSnapshot.read(context) { it[Keys.SHOW_SERIES] } ?: true
    val showWatching: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_WATCHING] ?: true }
    val showProviders: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_PROVIDERS] ?: false }

    suspend fun setShowMovies(enabled: Boolean) { context.dataStore.edit { it[Keys.SHOW_MOVIES] = enabled } }
    suspend fun setShowSeries(enabled: Boolean) { context.dataStore.edit { it[Keys.SHOW_SERIES] = enabled } }
    suspend fun setShowWatching(enabled: Boolean) { context.dataStore.edit { it[Keys.SHOW_WATCHING] = enabled } }
    suspend fun setShowProviders(enabled: Boolean) { context.dataStore.edit { it[Keys.SHOW_PROVIDERS] = enabled } }

    // "internal" | "vlc" | "mxplayer" | "system"
    val externalPlayer: Flow<String> = context.dataStore.data.map { it[Keys.EXTERNAL_PLAYER] ?: "internal" }
    suspend fun setExternalPlayer(player: String) { context.dataStore.edit { it[Keys.EXTERNAL_PLAYER] = player } }

    val dohEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.DOH_ENABLED] ?: false }
    suspend fun setDohEnabled(enabled: Boolean) { context.dataStore.edit { it[Keys.DOH_ENABLED] = enabled } }

    val pipEnabled: Flow<Boolean> = context.dataStore.data.map(readPipEnabled)
    suspend fun setPipEnabled(enabled: Boolean) { context.dataStore.edit { it[Keys.PIP_ENABLED] = enabled } }
    val dohProvider: Flow<String> = context.dataStore.data.map { it[Keys.DOH_PROVIDER] ?: "cloudflare" }
    suspend fun setDohProvider(provider: String) { context.dataStore.edit { it[Keys.DOH_PROVIDER] = provider } }
    val channelSortMode: Flow<Int> = context.dataStore.data.map { it[Keys.CHANNEL_SORT_MODE] ?: 0 }
    suspend fun setChannelSortMode(mode: Int) { context.dataStore.edit { it[Keys.CHANNEL_SORT_MODE] = mode } }

    val autoBackupEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_BACKUP_ENABLED] ?: false }
    suspend fun setAutoBackupEnabled(enabled: Boolean) { context.dataStore.edit { it[Keys.AUTO_BACKUP_ENABLED] = enabled } }

    val newEpisodeNotificationsEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.NEW_EPISODE_NOTIFICATIONS_ENABLED] ?: false }
    suspend fun setNewEpisodeNotificationsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.NEW_EPISODE_NOTIFICATIONS_ENABLED] = enabled }
    }

    /** Per-series "last known total episode count" marker NewEpisodeCheckWorker compares each
     * favorited series' current provider episode count against — a jump means new episodes
     * appeared since the last check. Keyed by seriesId, JSON-object-encoded like EPG_URLS. */
    suspend fun getNewEpisodeLastSeenCounts(): Map<Int, Int> {
        val json = context.dataStore.data.first()[Keys.NEW_EPISODE_LAST_SEEN_COUNTS] ?: "{}"
        val obj = org.json.JSONObject(json)
        val result = mutableMapOf<Int, Int>()
        obj.keys().forEach { key -> key.toIntOrNull()?.let { result[it] = obj.getInt(key) } }
        return result
    }

    suspend fun setNewEpisodeLastSeenCount(seriesId: Int, count: Int) {
        context.dataStore.edit { prefs ->
            val json = prefs[Keys.NEW_EPISODE_LAST_SEEN_COUNTS] ?: "{}"
            val obj = org.json.JSONObject(json)
            obj.put(seriesId.toString(), count)
            prefs[Keys.NEW_EPISODE_LAST_SEEN_COUNTS] = obj.toString()
        }
    }

    val lastChannelsFetchTime: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_CHANNELS_FETCH_TIME] ?: 0L }
    suspend fun setLastChannelsFetchTime(timeMs: Long) { context.dataStore.edit { it[Keys.LAST_CHANNELS_FETCH_TIME] = timeMs } }

    val lastPlayedServerIndex: Flow<Int> = context.dataStore.data.map { it[Keys.LAST_PLAYED_SERVER_INDEX] ?: -1 }
    val lastPlayedStreamId: Flow<Int> = context.dataStore.data.map { it[Keys.LAST_PLAYED_STREAM_ID] ?: -1 }
    suspend fun setLastPlayedChannel(serverIndex: Int, streamId: Int) {
        context.dataStore.edit {
            it[Keys.LAST_PLAYED_SERVER_INDEX] = serverIndex
            it[Keys.LAST_PLAYED_STREAM_ID] = streamId
        }
    }

    /**
     * The provider a live channel is playing from right now, in this process. Kept in memory: it
     * was saved, and only the player's onDestroy cleared it, so after a crash, a force-stop or
     * Android ending MKTV in the background it said "playing" for good, and every recording on
     * that provider warned about a live channel nobody was watching.
     */
    val livePlaybackActiveServerIndex: Flow<Int?> get() = livePlaybackNow
    suspend fun setLivePlaybackActive(serverIndex: Int) {
        livePlaybackNow.value = serverIndex
    }
    suspend fun clearLivePlaybackActive() {
        livePlaybackNow.value = null
        // A value an older version saved: nothing reads it any more.
        context.dataStore.edit { it.remove(Keys.LIVE_PLAYBACK_ACTIVE_SERVER_INDEX) }
    }


    // Gates HomeActivity's cold-start auto-refresh of merged/secondary providers' live channels
    // — without this, every single app launch re-hit every configured provider's API regardless
    // of how recently it last succeeded, which is wasted network traffic (and, for providers with
    // strict connection limits, actively counterproductive).
    val lastMergedChannelsRefresh: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_MERGED_CHANNELS_REFRESH] ?: 0L }
    suspend fun setLastMergedChannelsRefresh(timestamp: Long) {
        context.dataStore.edit { it[Keys.LAST_MERGED_CHANNELS_REFRESH] = timestamp }
    }

    /** When every extra provider's movies and series last downloaded without a failure. */
    val lastExtraCatalogRefresh: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_EXTRA_CATALOG_REFRESH] ?: 0L }
    suspend fun setLastExtraCatalogRefresh(timestamp: Long) {
        context.dataStore.edit { it[Keys.LAST_EXTRA_CATALOG_REFRESH] = timestamp }
    }
    /** When the extra providers' movies and series last started downloading, worked or not. */
    val lastExtraCatalogAttempt: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_EXTRA_CATALOG_ATTEMPT] ?: 0L }
    suspend fun setLastExtraCatalogAttempt(timestamp: Long) {
        context.dataStore.edit { it[Keys.LAST_EXTRA_CATALOG_ATTEMPT] = timestamp }
    }

    val preWarmOnFocus: Flow<Boolean> = context.dataStore.data.map { it[Keys.PRE_WARM_ON_FOCUS] ?: true }
    suspend fun setPreWarmOnFocus(enabled: Boolean) { context.dataStore.edit { it[Keys.PRE_WARM_ON_FOCUS] = enabled } }

    // Cinematic is mint until someone picks an accent of their own.
    val accentColor: Flow<String> = context.dataStore.data.map { readAccent(it) }
    private fun readAccent(p: Preferences) = p[Keys.ACCENT_COLOR] ?: readInterfaceMode(p).defaultAccent
    /** The accent now: its colour, and the other end of a gradient ("" for a plain one). */
    fun accentNow(): Pair<String, String> = PrefsSnapshot.read(context) { readAccent(it) to (it[Keys.ACCENT_COLOR_END] ?: "") }
    val accentColorEnd: Flow<String> = context.dataStore.data.map { it[Keys.ACCENT_COLOR_END] ?: "" }
    suspend fun setAccentColor(color: String) {
        // A plain solid pick (the existing preset swatches / custom hue picker) always clears
        // any previously-set gradient end color — otherwise switching from a gradient preset
        // back to a flat color would leave the old gradient's second color lingering and still
        // applied on focus rings/tab indicator.
        context.dataStore.edit {
            it[Keys.ACCENT_COLOR] = color
            it[Keys.ACCENT_COLOR_END] = ""
        }
    }
    suspend fun setAccentGradient(startColor: String, endColor: String) {
        context.dataStore.edit {
            it[Keys.ACCENT_COLOR] = startColor
            it[Keys.ACCENT_COLOR_END] = endColor
        }
    }

    suspend fun addFavoriteLiveCategoryId(categoryId: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_LIVE_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.FAVORITE_LIVE_CATEGORY_IDS] = current + categoryId
        }
    }

    suspend fun addFavoriteMergedCategoryId(key: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_MERGED_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.FAVORITE_MERGED_CATEGORY_IDS] = current + key
        }
    }

    suspend fun removeFavoriteMergedCategoryId(key: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_MERGED_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.FAVORITE_MERGED_CATEGORY_IDS] = current - key
        }
    }

    val hiddenMergedVodCategoryIds: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.HIDDEN_MERGED_VOD_CATEGORY_IDS] ?: emptySet() }

    suspend fun addHiddenMergedVodCategoryIds(keys: Set<String>) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_MERGED_VOD_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.HIDDEN_MERGED_VOD_CATEGORY_IDS] = current + keys
        }
    }

    suspend fun removeHiddenMergedVodCategoryId(key: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_MERGED_VOD_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.HIDDEN_MERGED_VOD_CATEGORY_IDS] = current - key
        }
    }

    val hiddenMergedSeriesCategoryIds: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.HIDDEN_MERGED_SERIES_CATEGORY_IDS] ?: emptySet() }

    suspend fun addHiddenMergedSeriesCategoryIds(keys: Set<String>) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_MERGED_SERIES_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.HIDDEN_MERGED_SERIES_CATEGORY_IDS] = current + keys
        }
    }

    suspend fun removeHiddenMergedSeriesCategoryId(key: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_MERGED_SERIES_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.HIDDEN_MERGED_SERIES_CATEGORY_IDS] = current - key
        }
    }

    val pendingHiddenMergedVodCategories: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.PENDING_HIDDEN_MERGED_VOD_CATEGORIES] ?: emptySet() }
    suspend fun setPendingHiddenMergedVodCategories(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_HIDDEN_MERGED_VOD_CATEGORIES] = keys }
    }

    val pendingHiddenMergedSeriesCategories: Flow<Set<String>> = context.dataStore.data
        .map { it[Keys.PENDING_HIDDEN_MERGED_SERIES_CATEGORIES] ?: emptySet() }
    suspend fun setPendingHiddenMergedSeriesCategories(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_HIDDEN_MERGED_SERIES_CATEGORIES] = keys }
    }

    suspend fun getExtraServers(): List<Triple<String,String,String>> {
        val json = context.dataStore.data.first()[Keys.EXTRA_SERVERS] ?: "[]"
        val arr = org.json.JSONArray(json)
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            Triple(obj.getString("url"), obj.getString("user"), obj.getString("pass"))
        }
    }

        val activeServerIndex: Flow<Int> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> prefs[Keys.ACTIVE_SERVER_INDEX] ?: -1 }

    suspend fun setActiveServerIndex(index: Int) {
        context.dataStore.edit { prefs -> prefs[Keys.ACTIVE_SERVER_INDEX] = index }
    }

    suspend fun saveExtraServers(servers: List<Triple<String,String,String>>) {
        val arr = org.json.JSONArray()
        servers.forEach { (url, user, pass) ->
            arr.put(org.json.JSONObject().apply {
                put("url", url); put("user", user); put("pass", pass)
            })
        }
        context.dataStore.edit { it[Keys.EXTRA_SERVERS] = arr.toString() }
    }

    /** Indices of the extra providers that are switched on, as a live Flow (getExtraServersWithNick
     * is a one-shot read) — so lists built from merged data drop a provider the moment it's
     * disabled in Settings, not only on the next app start. Same "enabled" default as below. */
    /** A new value each time the list of extra providers changes; never the logins themselves. */
    val extraServersChanged: Flow<Int> = context.dataStore.data.map { it[Keys.EXTRA_SERVERS].hashCode() }.distinctUntilChanged()

    val enabledExtraServerIndices: Flow<Set<Int>> = context.dataStore.data.map { p ->
        val arr = org.json.JSONArray(p[Keys.EXTRA_SERVERS] ?: "[]")
        (0 until arr.length()).filter { arr.getJSONObject(it).optString("enabled", "true").toBoolean() }.toSet()
    }.distinctUntilChanged()

    suspend fun getExtraServersWithNick(): List<List<String>> {
        val json = context.dataStore.data.first()[Keys.EXTRA_SERVERS] ?: "[]"
        val arr = org.json.JSONArray(json)
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            // "epg" (index 4) used to be silently dropped here even though the Add/Edit
            // Provider dialog always sent it — the per-provider EPG URL field looked like it
            // never saved, when really it was being read back as if it didn't exist.
            listOf(
                obj.getString("url"), obj.getString("user"), obj.getString("pass"),
                obj.optString("nick", ""), obj.optString("epg", ""),
                // "enabled" (index 5) — optString default "true" means every existing install's
                // already-saved providers stay enabled with zero migration needed.
                obj.optString("enabled", "true"),
                // "type" (index 6) — "xtream" (default, every existing install) or "m3u". Same
                // optString-default backward-compat approach as "enabled" above. See
                // XtreamRepository.ConfiguredServer.type kdoc for what this actually changes.
                obj.optString("type", "xtream"),
                // "m3uUrl" (index 7) — only meaningful when type == "m3u": the playlist URL this
                // source was imported from, if any (blank when imported by pasting text instead,
                // which has nothing to re-fetch from later).
                obj.optString("m3uUrl", "")
            )
        }
    }

    suspend fun saveExtraServersWithNick(servers: List<List<String>>, removedIndex: Int? = null) {
        val arr = org.json.JSONArray()
        servers.forEach { s ->
            arr.put(org.json.JSONObject().apply {
                put("url", s[0]); put("user", s[1]); put("pass", s[2])
                put("nick", s.getOrElse(3) { "" }); put("epg", s.getOrElse(4) { "" })
                put("enabled", s.getOrElse(5) { "true" })
                put("type", s.getOrElse(6) { "xtream" }); put("m3uUrl", s.getOrElse(7) { "" })
            })
        }
        context.dataStore.edit { prefs ->
            val old = try {
                parseExtraServers(prefs[Keys.EXTRA_SERVERS] ?: "[]")
            } catch (_: org.json.JSONException) {
                emptyList()
            }
            val stored = prefs[Keys.CHANNEL_AUDIO_DELAY_MS] ?: ""
            val moved = if (removedIndex != null && removedIndex >= 0) {
                com.iptvapp.util.ChannelAudioDelay.shiftedAfterRemoval(removedIndex, old.size)
            } else {
                com.iptvapp.util.ChannelAudioDelay.movedIndices(
                    old.map { extraAccountIdentity(it) },
                    servers.map { extraAccountIdentity(it) },
                )
            }
            val reindexed = com.iptvapp.util.ChannelAudioDelay.reindex(stored, moved)
            if (reindexed != stored) prefs[Keys.CHANNEL_AUDIO_DELAY_MS] = reindexed
            val sync = prefs[Keys.PLAYBACK_SYNC] ?: ""
            val syncMoved = com.iptvapp.util.PlaybackSync.reindex(sync, moved)
            if (syncMoved != sync) prefs[Keys.PLAYBACK_SYNC] = syncMoved
            com.iptvapp.util.PlaybackSync.session.clear()
            // Home rows someone made point at providers by index too: they follow theirs, or drop it.
            for (key in listOf(Keys.HOME_LAYOUT_TV, Keys.HOME_LAYOUT_PHONE)) {
                val layout = prefs[key]
                val next = com.iptvapp.data.home.HomeLayout.reindexJson(layout, moved, primaryChanged = false)
                if (next != null && next != layout) prefs[key] = next
            }
            val top = prefs[Keys.TOP_FAVORITES]
            val topNext = com.iptvapp.data.home.TopFavorites.reindexJson(top, moved, primaryChanged = false)
            if (topNext != null && topNext != top) prefs[Keys.TOP_FAVORITES] = topNext
            val recent = prefs[Keys.RECENT_CHANNELS]
            val recentNext = com.iptvapp.util.RecentChannels.reindexJson(recent, moved, primaryChanged = false)
            if (recentNext != null && recentNext != recent) prefs[Keys.RECENT_CHANNELS] = recentNext
            prefs[Keys.EXTRA_SERVERS] = arr.toString()
        }
    }

    /** Same account across a password or nickname edit. Empty when the slot is not an account. */
    private fun accountIdentity(url: String, username: String): String {
        val host = url.trim()
        val user = username.trim()
        return if (host.isEmpty() && user.isEmpty()) "" else "$host\n$user"
    }

    private fun extraAccountIdentity(server: List<String>): String {
        val type = server.getOrElse(6) { "xtream" }
        if (type == "m3u") {
            val playlist = server.getOrElse(7) { "" }.trim()
            return if (playlist.isEmpty()) "" else "m3u\n$playlist"
        }
        return accountIdentity(server.getOrElse(0) { "" }, server.getOrElse(1) { "" })
    }

    private fun parseExtraServers(json: String): List<List<String>> {
        val arr = org.json.JSONArray(json)
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            listOf(
                obj.optString("url", ""), obj.optString("user", ""), obj.optString("pass", ""),
                obj.optString("nick", ""), obj.optString("epg", ""),
                obj.optString("enabled", "true"),
                obj.optString("type", "xtream"),
                obj.optString("m3uUrl", ""),
            )
        }
    }

        val serverNickname: Flow<String> = context.dataStore.data
        .map { it[Keys.SERVER_NICKNAME] ?: "" }

    suspend fun firstSetupCatalogPendingNow(): Boolean = context.dataStore.data.first()[Keys.FIRST_SETUP_CATALOG_PENDING] ?: false
    suspend fun setFirstSetupCatalogPending(pending: Boolean) {
        context.dataStore.edit { it[Keys.FIRST_SETUP_CATALOG_PENDING] = pending; it[Keys.FIRST_SETUP_CATALOG_TRIES] = 0 }
    }

    /**
     * One Home launch tried to finish first-time setup. It stays pending after a failure so the next
     * launch tries again, but only [FirstSetupRetry.MAX_TRIES] times: some live-only plans answer the
     * movie or series request with an error every time, and those would otherwise be asked forever.
     */
    suspend fun finishFirstSetupCatalogTry(failed: Boolean) {
        context.dataStore.edit {
            val next = FirstSetupRetry.next(failed, it[Keys.FIRST_SETUP_CATALOG_TRIES] ?: 0)
            it[Keys.FIRST_SETUP_CATALOG_PENDING] = next != null
            it[Keys.FIRST_SETUP_CATALOG_TRIES] = next ?: 0
        }
    }

    suspend fun setServerNickname(nickname: String) {
        context.dataStore.edit { it[Keys.SERVER_NICKNAME] = nickname }
    }

    val pendingFavoriteChannelIds: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_FAV_CHANNEL_IDS] ?: emptySet() }

    suspend fun setPendingFavoriteChannelIds(ids: Set<Int>) {
        context.dataStore.edit { it[Keys.PENDING_FAV_CHANNEL_IDS] = ids.map { id -> id.toString() }.toSet() }
    }

    val pendingFavoriteVodIds: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_FAV_VOD_IDS] ?: emptySet() }
    suspend fun setPendingFavoriteVodIds(ids: Set<Int>) {
        context.dataStore.edit { it[Keys.PENDING_FAV_VOD_IDS] = ids.map { id -> id.toString() }.toSet() }
    }

    val pendingFavoriteVodSeriesOwner: Flow<String> = context.dataStore.data.map { it[Keys.PENDING_FAV_VOD_SERIES_OWNER] ?: "" }
    suspend fun setPendingFavoriteVodSeriesOwner(owner: String) {
        context.dataStore.edit { it[Keys.PENDING_FAV_VOD_SERIES_OWNER] = owner }
    }

    val pendingFavoriteSeriesIds: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_FAV_SERIES_IDS] ?: emptySet() }
    suspend fun setPendingFavoriteSeriesIds(ids: Set<Int>) {
        context.dataStore.edit { it[Keys.PENDING_FAV_SERIES_IDS] = ids.map { id -> id.toString() }.toSet() }
    }

    suspend fun clearPendingFavoriteChannelIds() {
        context.dataStore.edit { it[Keys.PENDING_FAV_CHANNEL_IDS] = emptySet() }
    }

    /** Restored custom channel numbers still waiting for their channels: "owner" first, then "streamId|number". */
    val pendingCustomChannelNumbers: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_CUSTOM_CHANNEL_NUMBERS] ?: emptySet() }
    suspend fun setPendingCustomChannelNumbers(entries: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_CUSTOM_CHANNEL_NUMBERS] = entries }
    }

    val pendingPrimaryChannelFolders: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_PRIMARY_CHANNEL_FOLDERS] ?: emptySet() }
    suspend fun setPendingPrimaryChannelFolders(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_PRIMARY_CHANNEL_FOLDERS] = keys }
    }

    val pendingMergedFavorites: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_FAVORITES] ?: emptySet() }
    suspend fun setPendingMergedFavorites(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_FAVORITES] = keys }
    }

    val pendingMergedFavoriteCategories: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_FAVORITE_CATEGORIES] ?: emptySet() }
    suspend fun setPendingMergedFavoriteCategories(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_FAVORITE_CATEGORIES] = keys }
    }

    val pendingMergedChannelFolders: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_CHANNEL_FOLDERS] ?: emptySet() }
    suspend fun setPendingMergedChannelFolders(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_CHANNEL_FOLDERS] = keys }
    }

    val pendingMergedVodFavorites: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_VOD_FAVORITES] ?: emptySet() }
    suspend fun setPendingMergedVodFavorites(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_VOD_FAVORITES] = keys }
    }

    val pendingMergedVodFolders: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_VOD_FOLDERS] ?: emptySet() }
    suspend fun setPendingMergedVodFolders(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_VOD_FOLDERS] = keys }
    }

    val pendingMergedSeriesFavorites: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_SERIES_FAVORITES] ?: emptySet() }
    suspend fun setPendingMergedSeriesFavorites(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_SERIES_FAVORITES] = keys }
    }

    val pendingMergedSeriesFolders: Flow<Set<String>> = context.dataStore.data.map { it[Keys.PENDING_MERGED_SERIES_FOLDERS] ?: emptySet() }
    suspend fun setPendingMergedSeriesFolders(keys: Set<String>) {
        context.dataStore.edit { it[Keys.PENDING_MERGED_SERIES_FOLDERS] = keys }
    }

    suspend fun setFavoriteLiveCategoryIds(ids: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.FAVORITE_LIVE_CATEGORY_IDS] = ids
        }
    }

    suspend fun removeFavoriteLiveCategoryId(categoryId: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_LIVE_CATEGORY_IDS] ?: emptySet()
            prefs[Keys.FAVORITE_LIVE_CATEGORY_IDS] = current - categoryId
        }
    }

    // ─── Cross-device sync ───────────────────────────────────────────────────

    val syncEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.SYNC_ENABLED] ?: false }
    val lastSyncTime: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_SYNC_TIME] ?: 0L }

    suspend fun setSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SYNC_ENABLED] = enabled }
    }

    suspend fun getSyncGistId(): String {
        return context.dataStore.data.first()[Keys.SYNC_GIST_ID] ?: ""
    }

    suspend fun setSyncGistId(id: String) {
        context.dataStore.edit { it[Keys.SYNC_GIST_ID] = id }
    }

    // ── Recent Channels (the player's quick-switcher drawer; see util/RecentChannels) ──

    suspend fun getRecentChannels(): List<com.iptvapp.util.RecentChannel> =
        com.iptvapp.util.RecentChannels.fromJson(context.dataStore.data.first()[Keys.RECENT_CHANNELS])

    /** Puts [channel] first. Read and written in one edit, so two quick tunes can't lose one. */
    suspend fun pushRecentChannel(channel: com.iptvapp.util.RecentChannel) {
        context.dataStore.edit {
            val list = com.iptvapp.util.RecentChannels.fromJson(it[Keys.RECENT_CHANNELS])
            it[Keys.RECENT_CHANNELS] = com.iptvapp.util.RecentChannels.toJson(com.iptvapp.util.RecentChannels.push(list, channel))
        }
    }

    suspend fun removeRecentChannels(gone: List<Pair<Int, Int>>) {
        if (gone.isEmpty()) return
        context.dataStore.edit {
            var list = com.iptvapp.util.RecentChannels.fromJson(it[Keys.RECENT_CHANNELS])
            gone.forEach { (server, id) -> list = com.iptvapp.util.RecentChannels.remove(list, server, id) }
            it[Keys.RECENT_CHANNELS] = com.iptvapp.util.RecentChannels.toJson(list)
        }
    }

    // Every code the user successfully pairs with is remembered here (most-recent first, capped
    // at 10) so re-pairing with a device they've already used doesn't mean re-typing the code.
    suspend fun getSavedPairingCodes(): List<String> {
        val json = context.dataStore.data.first()[Keys.SAVED_PAIRING_CODES] ?: "[]"
        val arr = org.json.JSONArray(json)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    suspend fun addSavedPairingCode(code: String) {
        if (code.isBlank()) return
        val existing = getSavedPairingCodes().filter { it != code }
        val updated = (listOf(code) + existing).take(10)
        val arr = org.json.JSONArray()
        updated.forEach { arr.put(it) }
        context.dataStore.edit { it[Keys.SAVED_PAIRING_CODES] = arr.toString() }
    }

    suspend fun removeSavedPairingCode(code: String) {
        val updated = getSavedPairingCodes().filter { it != code }
        val arr = org.json.JSONArray()
        updated.forEach { arr.put(it) }
        context.dataStore.edit { it[Keys.SAVED_PAIRING_CODES] = arr.toString() }
    }

    suspend fun setLastSyncTime(timeMillis: Long) {
        context.dataStore.edit { it[Keys.LAST_SYNC_TIME] = timeMillis }
    }

    // ─── Feature C: Bandwidth Budget Mode ────────────────────────────────────

    /** Monthly cap in GB for one provider (serverIndex, -1 = primary). 0 = no cap set. */
    suspend fun getBandwidthCapGb(serverIndex: Int): Int =
        context.dataStore.data.first()[Keys.bandwidthCapGbKey(serverIndex)] ?: 0
    fun bandwidthCapGbFlow(serverIndex: Int): Flow<Int> =
        context.dataStore.data.map { it[Keys.bandwidthCapGbKey(serverIndex)] ?: 0 }
    suspend fun setBandwidthCapGb(serverIndex: Int, gb: Int) {
        context.dataStore.edit { it[Keys.bandwidthCapGbKey(serverIndex)] = gb }
    }

    suspend fun hasWarnedThreshold(serverIndex: Int, yearMonth: String, thresholdPercent: Int): Boolean =
        context.dataStore.data.first()[Keys.bandwidthWarnedKey(serverIndex, thresholdPercent, yearMonth)] ?: false

    suspend fun markWarnedThreshold(serverIndex: Int, yearMonth: String, thresholdPercent: Int) {
        context.dataStore.edit { it[Keys.bandwidthWarnedKey(serverIndex, thresholdPercent, yearMonth)] = true }
    }

    // ─── Feature A: Auto-Generated VOD Trailers ──────────────────────────────

    val vodAutoPreviewEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.VOD_AUTO_PREVIEW_ENABLED] ?: true }
    suspend fun setVodAutoPreviewEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VOD_AUTO_PREVIEW_ENABLED] = enabled }
    }

    // Live-channel focus preview — see Keys.LIVE_CHANNEL_PREVIEW_ENABLED's kdoc for why this
    // defaults to false, unlike vodAutoPreviewEnabled above.
    val liveChannelPreviewEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.LIVE_CHANNEL_PREVIEW_ENABLED] ?: false }
    suspend fun setLiveChannelPreviewEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LIVE_CHANNEL_PREVIEW_ENABLED] = enabled }
    }

    // Data Saver — caps the video quality the player will pick (see PlayerActivity.buildPlayer).
    // Off by default; only helps on streams the provider offers in more than one quality.
    val dataSaverEnabled: Flow<Boolean> = context.dataStore.data.map(readDataSaverEnabled)
    suspend fun setDataSaverEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DATA_SAVER_ENABLED] = enabled }
    }
}
