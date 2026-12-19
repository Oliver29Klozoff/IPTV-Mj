package com.iptvapp.screensaver

import org.json.JSONArray
import org.json.JSONObject

/** The five screensaver looks. [ROTATE] isn't one: it takes turns through [ScreensaverSettings.rotation]. */
enum class ScreensaverMode(val id: String, val label: String) {
    DASHBOARD("dashboard", "Smart Dashboard"),
    CINEMATIC("cinematic", "Cinematic Movie Showcase"),
    LIVE_TV("live", "Live TV Showcase"),
    PHOTOS("photos", "Ambient Photo Slideshow"),
    CLOCK("clock", "Minimal Clock");

    companion object {
        fun of(id: String?): ScreensaverMode? = entries.firstOrNull { it.id == id }
    }
}

/** Dashboard pieces that can be shown or hidden one by one. */
enum class ScreensaverWidget(val id: String, val label: String, val personal: Boolean) {
    CLOCK("clock", "Clock", false),
    DATE("date", "Date", false),
    WEATHER("weather", "Weather", false),
    ON_NOW("on_now", "On now on your favorites", true),
    RECOMMENDED("recommended", "Recommended movies & series", false),
    CONTINUE("continue", "Continue Watching", true),
    SPORTS("sports", "Upcoming sports", false),
    SCORES("scores", "Live scores", false);

    companion object {
        fun of(id: String?): ScreensaverWidget? = entries.firstOrNull { it.id == id }
    }
}

enum class PhotoSource(val id: String, val label: String) {
    ARTWORK("artwork", "Movie & series artwork"),
    SCENIC("scenic", "Scenic light (made on the device)"),
    PERSONAL("personal", "My photos (stay on this device)");

    companion object {
        fun of(id: String?): PhotoSource? = entries.firstOrNull { it.id == id }
    }
}

enum class NightMode(val id: String, val label: String) {
    OFF("off", "Off"),
    AUTO("auto", "10 PM to 6 AM"),
    ON("on", "Always");

    companion object {
        fun of(id: String?): NightMode? = entries.firstOrNull { it.id == id }
    }
}

enum class AnimationSpeed(val id: String, val label: String, val factor: Float) {
    OFF("off", "Off (still)", 0f),
    SLOW("slow", "Slow", 1.6f),
    NORMAL("normal", "Normal", 1f);

    companion object {
        fun of(id: String?): AnimationSpeed? = entries.firstOrNull { it.id == id }
    }
}

/** A place the person typed for weather. Only a town's centre, never the device's location. */
data class WeatherPlace(val name: String, val latitude: Double, val longitude: Double)

/**
 * Settings → Interactive Screensaver. Saved as one JSON value in MKTV's settings store
 * (PreferencesManager.screensaverSettings); anything missing or unreadable falls back to the
 * default, so an older or damaged value never breaks the screen.
 *
 * Automatic start is off until the person turns it on ([enabled]).
 */
data class ScreensaverSettings(
    val enabled: Boolean = false,
    val idleMinutes: Int = 5,
    /** Null = take turns through [rotation]. */
    val mode: ScreensaverMode? = ScreensaverMode.DASHBOARD,
    val rotation: Set<ScreensaverMode> = setOf(ScreensaverMode.DASHBOARD, ScreensaverMode.CINEMATIC, ScreensaverMode.LIVE_TV),
    val rotateMinutes: Int = 5,
    /** 20–100 %. */
    val brightness: Int = 80,
    val animation: AnimationSpeed = AnimationSpeed.NORMAL,
    /** Null = follow the device's 12/24-hour setting. */
    val clock24: Boolean? = null,
    val weatherPlace: WeatherPlace? = null,
    val celsius: Boolean = false,
    /** Favorite channels to show; empty = the first favorites. */
    val channels: List<Int> = emptyList(),
    /** Decade starts (1980, 1990…). Empty = any decade from [FIRST_DECADE] on. */
    val decades: Set<Int> = DEFAULT_DECADES,
    /** MovieGenres ids; empty = every genre. */
    val genres: Set<String> = emptySet(),
    val widgets: Set<ScreensaverWidget> = ScreensaverWidget.entries.toSet(),
    val night: NightMode = NightMode.AUTO,
    /** Leaves out what someone watched or favourited (Continue Watching, favourites' programmes). */
    val hidePersonal: Boolean = false,
    val photoSource: PhotoSource = PhotoSource.ARTWORK,
) {
    /** The modes this screensaver can show, in order (never empty). */
    val modes: List<ScreensaverMode>
        get() = mode?.let { listOf(it) }
            ?: ScreensaverMode.entries.filter { it in rotation }.ifEmpty { listOf(ScreensaverMode.DASHBOARD) }

    fun shows(widget: ScreensaverWidget): Boolean = widget in widgets && !(hidePersonal && widget.personal)

    fun toJson(): JSONObject = JSONObject()
        .put("v", 1)
        .put("enabled", enabled)
        .put("idle", idleMinutes)
        .put("mode", mode?.id ?: ROTATE)
        .put("rotation", JSONArray(rotation.map { it.id }))
        .put("rotateMin", rotateMinutes)
        .put("brightness", brightness)
        .put("animation", animation.id)
        .put("clock", when (clock24) { null -> "auto"; true -> "24"; false -> "12" })
        .apply {
            weatherPlace?.let { put("place", JSONObject().put("name", it.name).put("lat", it.latitude).put("lon", it.longitude)) }
        }
        .put("celsius", celsius)
        .put("channels", JSONArray(channels))
        .put("decades", JSONArray(decades.sorted()))
        .put("genres", JSONArray(genres.sorted()))
        .put("widgets", JSONArray(widgets.map { it.id }))
        .put("night", night.id)
        .put("hidePersonal", hidePersonal)
        .put("photos", photoSource.id)

    companion object {
        const val ROTATE = "rotate"
        const val FIRST_DECADE = 1980
        val IDLE_CHOICES = listOf(1, 3, 5, 10, 15, 30)
        val ROTATE_CHOICES = listOf(1, 2, 5, 10, 15)
        val BRIGHTNESS_CHOICES = listOf(20, 40, 60, 80, 100)
        val DECADE_CHOICES = listOf(1980, 1990, 2000, 2010, 2020)
        val DEFAULT_DECADES = DECADE_CHOICES.toSet()
        const val MAX_CHANNELS = 8

        fun fromJson(raw: String?): ScreensaverSettings {
            val d = ScreensaverSettings()
            val o = try { if (raw.isNullOrBlank()) return d else JSONObject(raw) } catch (_: Exception) { return d }
            fun strings(key: String): List<String>? = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }
            fun ints(key: String): List<Int>? = o.optJSONArray(key)?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.opt(i).let { v -> (v as? Number)?.toInt() ?: v?.toString()?.toIntOrNull() } }
            }
            val modeId = o.optString("mode", d.mode!!.id)
            return ScreensaverSettings(
                enabled = o.optBoolean("enabled", d.enabled),
                idleMinutes = o.optInt("idle", d.idleMinutes).takeIf { it in IDLE_CHOICES } ?: d.idleMinutes,
                mode = if (modeId == ROTATE) null else ScreensaverMode.of(modeId) ?: d.mode,
                rotation = strings("rotation")?.mapNotNull { ScreensaverMode.of(it) }?.toSet()?.ifEmpty { null } ?: d.rotation,
                rotateMinutes = o.optInt("rotateMin", d.rotateMinutes).takeIf { it in ROTATE_CHOICES } ?: d.rotateMinutes,
                brightness = o.optInt("brightness", d.brightness).coerceIn(20, 100),
                animation = AnimationSpeed.of(o.optString("animation")) ?: d.animation,
                clock24 = when (o.optString("clock", "auto")) { "24" -> true; "12" -> false; else -> null },
                weatherPlace = o.optJSONObject("place")?.let { p ->
                    val name = p.optString("name").trim()
                    val lat = p.optDouble("lat", Double.NaN)
                    val lon = p.optDouble("lon", Double.NaN)
                    if (name.isEmpty() || lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null
                    else WeatherPlace(name.take(80), lat, lon)
                },
                celsius = o.optBoolean("celsius", d.celsius),
                channels = ints("channels")?.distinct()?.take(MAX_CHANNELS) ?: d.channels,
                decades = ints("decades")?.filter { it in DECADE_CHOICES }?.toSet() ?: d.decades,
                genres = strings("genres")?.filter { it.isNotBlank() }?.toSet() ?: d.genres,
                widgets = strings("widgets")?.mapNotNull { ScreensaverWidget.of(it) }?.toSet() ?: d.widgets,
                night = NightMode.of(o.optString("night")) ?: d.night,
                hidePersonal = o.optBoolean("hidePersonal", d.hidePersonal),
                photoSource = PhotoSource.of(o.optString("photos")) ?: d.photoSource,
            )
        }
    }
}
