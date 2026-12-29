package com.iptvapp.data.setup

import org.json.JSONArray
import org.json.JSONObject

/**
 * The only settings a setup may carry: a typed allowlist of PreferencesManager key names. A key not
 * here is never read into a setup and never written from one, so logins, provider and guide links,
 * keys and tokens, pairing and support settings, health sharing, notifications, silent updates,
 * crash reports, recordings and backups can't travel, whatever a file says.
 */
object SetupSettings {

    enum class Type { BOOL, INT, FLOAT, ID, LANG, COLOR, TEXT, JSON, SCREENSAVER }

    /**
     * One setting. [hardware]: chosen for the device's own screen and sound system (tunneling,
     * Dolby Vision, passthrough, frame rate), so it is only applied between devices of the same kind
     * (TV to TV, phone to phone). [range] bounds numbers; [max] bounds text length.
     */
    class Setting(
        val key: String,
        val type: Type,
        val section: SetupSection,
        val label: String,
        val hardware: Boolean = false,
        val range: ClosedFloatingPointRange<Double>? = null,
        val max: Int = 40,
    )

    private fun b(key: String, s: SetupSection, label: String, hardware: Boolean = false) = Setting(key, Type.BOOL, s, label, hardware)
    private fun i(key: String, s: SetupSection, label: String, lo: Int, hi: Int, hardware: Boolean = false) =
        Setting(key, Type.INT, s, label, hardware, lo.toDouble()..hi.toDouble())
    private fun f(key: String, s: SetupSection, label: String, lo: Double, hi: Double) = Setting(key, Type.FLOAT, s, label, range = lo..hi)
    private fun id(key: String, s: SetupSection, label: String) = Setting(key, Type.ID, s, label)

    private val A = SetupSection.APPEARANCE
    private val X = SetupSection.ACCESSIBILITY
    private val H = SetupSection.HOME
    private val G = SetupSection.GUIDE
    private val P = SetupSection.PLAYBACK

    val all: List<Setting> = listOf(
        Setting("accent_color", Type.COLOR, A, "Accent colour"),
        Setting("accent_color_end", Type.COLOR, A, "Accent gradient"),
        id("interface_mode", A, "Classic or Cinematic"),
        id("app_base_theme", A, "Theme"),
        b("amoled_black", A, "Pure black (older MKTV)"),
        id("home_card_density", A, "Card size"),

        b("accessibility_senior_mode_enabled", X, "High-Visibility mode"),
        f("accessibility_font_scale", X, "Text size", 0.5, 3.0),
        b("accessibility_extended_osd_timeout", X, "Longer on-screen controls"),
        b("accessibility_high_contrast_focus", X, "High-contrast focus"),
        id("accessibility_senior_prev_card_density", X, "Card size before High-Visibility"),

        Setting("home_layout_tv", Type.JSON, H, "TV Home layout", max = 16_000),
        Setting("home_layout_phone", Type.JSON, H, "Phone Home layout", max = 16_000),
        Setting("tv_sidebar_config", Type.JSON, H, "TV sidebar", max = 8_000),
        id("home_persona_tv", H, "TV viewing style"),
        id("home_persona_phone", H, "Phone viewing style"),
        id("tv_home_mini_player_mode", H, "TV Home mini player"),
        i("home_smart_row_limit", H, "Cards per row", 0, 200),
        b("home_auto_collapse_empty_rows", H, "Hide empty rows"),
        b("home_continue_watching_hide_completed", H, "Hide finished in Continue Watching"),
        b("show_movies", H, "Movies tab"),
        b("show_series", H, "Series tab"),
        b("show_watching", H, "Watching tab"),
        b("show_providers", H, "Providers tab"),
        Setting("favorite_other_genre_label", Type.TEXT, H, "Name of the Other genre chip"),

        i("epg_auto_refresh_hours", G, "Guide refresh", 0, 168),
        b("epg_refresh_missing_only", G, "Refresh only missing guide"),
        b("usa_only_channels", G, "US channels only"),
        id("channel_lcn_mode", G, "Channel numbering"),
        b("channel_direct_number_tuning", G, "Number keys tune"),
        i("channel_sort_mode", G, "Channel order", 0, 20),
        b("combine_duplicates", G, "Combine duplicate channels"),
        i("smart_channel_display", G, "Smart Channels display", 0, 10),
        i("smart_auto_backup", G, "Smart Channels backup feed", 0, 10),
        i("smart_prefer_healthy", G, "Smart Channels healthy feed", 0, 10),
        b("english_only_movies", G, "English movies only"),
        b("provider_group_order", G, "Groups in provider order"),
        b("live_scores", G, "Live scores"),
        Setting("favorite_teams", Type.JSON, G, "Favorite teams", max = 8_000),
        Setting("sports_preferred_networks", Type.JSON, G, "Preferred sports networks", max = 4_000),

        id("preferred_format", P, "Stream format"),
        Setting("preferred_audio_language", Type.LANG, P, "Audio language"),
        Setting("preferred_subtitle_language", Type.LANG, P, "Subtitle language"),
        b("subtitles_enabled", P, "Subtitles on"),
        f("subtitle_size_scale", P, "Subtitle size", 0.3, 4.0),
        i("subtitle_vertical_offset_dp", P, "Subtitle position", -500, 500),
        b("subtitle_bold", P, "Bold subtitles"),
        i("subtitle_text_color", P, "Subtitle colour", Int.MIN_VALUE, Int.MAX_VALUE),
        i("subtitle_background_color", P, "Subtitle background", Int.MIN_VALUE, Int.MAX_VALUE),
        b("subtitle_outline_enabled", P, "Subtitle outline"),
        i("subtitle_outline_color", P, "Subtitle outline colour", Int.MIN_VALUE, Int.MAX_VALUE),
        b("autoplay_next_episode_enabled", P, "Play next episode"),
        b("prefer_reliable_copy", P, "Prefer the reliable copy"),
        i("timeshift_minutes", P, "Pause live TV", 0, 600),
        i("sports_mode", P, "Sports mode", 0, 10),
        i("picture_mode", P, "Picture mode", 0, 20),
        b("extra_buffering_enabled", P, "Extra buffering"),
        id("extra_buffering_mode", P, "Extra buffering (Auto, On or Off)"),
        b("auto_backup_feed", P, "Switch to a backup feed"),
        b("pip_enabled", P, "Picture-in-picture"),
        b("pre_warm_on_focus", P, "Start channels early"),
        i("channel_zap_debounce_ms", P, "Channel change delay", 0, 5_000),
        id("live_reconnect_speed", P, "Reconnect speed"),
        b("seek_preview_pictures", P, "Seek preview pictures"),
        b("vod_auto_preview_enabled", P, "Movie previews"),
        b("live_channel_preview_enabled", P, "Channel previews"),
        b("data_saver_enabled", P, "Data saver"),
        Setting("mosaic_layouts", Type.JSON, P, "Multi-view layouts", max = 8_000),
        b("tunneled_playback_enabled", P, "Tunneled playback", hardware = true),
        b("dv7_fallback_enabled", P, "Dolby Vision fallback", hardware = true),
        b("audio_passthrough_fallback_enabled", P, "Audio passthrough fallback", hardware = true),
        i("frame_rate_match", P, "Match frame rate", 0, 10, hardware = true),

        Setting("interactive_screensaver", Type.SCREENSAVER, SetupSection.SCREENSAVER, "Screensaver", max = 8_000),
    )

    val byKey: Map<String, Setting> = all.associateBy { it.key }

    fun keys(section: SetupSection): List<String> = all.filter { it.section == section }.map { it.key }

    private val ID = Regex("[A-Za-z0-9_.-]{0,40}")
    private val LANG = Regex("[A-Za-z0-9_-]{0,24}")
    private val COLOR = Regex("#?[0-9A-Fa-f]{0,8}")

    /**
     * [raw] as [s] keeps it (Boolean, Int, Double or String), or null when it isn't a valid value.
     * Text is never accepted when it looks like a link, an address or a path.
     */
    fun accept(s: Setting, raw: Any?): Any? = when (s.type) {
        Type.BOOL -> raw as? Boolean
        Type.INT -> (raw as? Number)?.takeIf { it is Int || it is Long || it.toDouble() == Math.floor(it.toDouble()) }
            ?.toLong()?.takeIf { v -> s.range == null || v.toDouble() in s.range }?.toInt()
        Type.FLOAT -> (raw as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() && (s.range == null || it in s.range) }
        Type.ID -> (raw as? String)?.takeIf { ID.matches(it) }
        Type.LANG -> (raw as? String)?.takeIf { LANG.matches(it) }
        Type.COLOR -> (raw as? String)?.takeIf { COLOR.matches(it) }
        Type.TEXT -> (raw as? String)?.let { SetupText.clean(it, s.max) }?.takeIf { !SetupText.looksLikeLink(it) }
        Type.JSON -> (raw as? String)?.takeIf { it.length <= s.max && SetupText.safeJson(it) }
        Type.SCREENSAVER -> (raw as? String)?.takeIf { it.length <= s.max && SetupText.safeJson(it) }
    }
}

/** Text checks shared by the setup reader and writer. */
object SetupText {
    private val LINKISH = Regex("""(?i)(://|^/|\\|\bhttps?\b|\bwww\.|\b\d{1,3}(\.\d{1,3}){3}\b|\bfile:|\bcontent:|@|\.(m3u8?|ts|mkv|mp4|xml)\b)""")

    fun looksLikeLink(s: String): Boolean = LINKISH.containsMatchIn(s)

    /** One line, control characters out, trimmed to [max]. */
    fun clean(s: String, max: Int): String =
        s.replace(Regex("[\\p{Cntrl}\\u2028\\u2029]"), " ").replace(Regex("\\s+"), " ").trim().take(max).trim()

    /**
     * [text] is JSON (object or array) whose strings don't look like links and that is no deeper than
     * a few levels.
     */
    fun safeJson(text: String): Boolean {
        val t = text.trim()
        val root: Any = try {
            when {
                t.startsWith("{") -> JSONObject(t)
                t.startsWith("[") -> JSONArray(t)
                else -> return t.length <= 400 && !looksLikeLink(t)
            }
        } catch (_: Exception) {
            return false
        }
        var nodes = 0
        fun ok(v: Any?, depth: Int): Boolean {
            if (++nodes > 4_000 || depth > 8) return false
            return when (v) {
                is JSONObject -> v.keys().asSequence().all { k -> !looksLikeLink(k) && ok(v.opt(k), depth + 1) }
                is JSONArray -> (0 until v.length()).all { ok(v.opt(it), depth + 1) }
                is String -> v.length <= 400 && !looksLikeLink(v)
                else -> true
            }
        }
        return ok(root, 0)
    }
}
