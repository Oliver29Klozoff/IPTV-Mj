package com.iptvapp.screensaver

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Weather for the screensaver from Open-Meteo (free, no key, no account). Only the town the
 * person typed is sent (its name to look it up, then its centre's coordinates); the device's
 * location is never read. One forecast at most every [MAX_AGE_MS] per place, kept on the device,
 * so the screensaver never polls. Offline or failing, it says so instead of showing a guess.
 */
object ScreensaverWeather {

    data class Now(
        val place: String,
        val temperatureC: Double,
        val code: Int,
        val highC: Double?,
        val lowC: Double?,
        val fetchedAtMs: Long,
    ) {
        val summary: String get() = describe(code)
        fun temp(celsius: Boolean, c: Double = temperatureC): String =
            if (celsius) "${Math.round(c)}°C" else "${Math.round(c * 9 / 5 + 32)}°F"
    }

    const val MAX_AGE_MS = 30 * 60_000L
    /** Older than this, a kept forecast isn't shown at all. */
    const val SHOW_LIMIT_MS = 3 * 60 * 60_000L
    private const val PREFS = "screensaver_weather"

    /** WMO weather codes, as Open-Meteo sends them. */
    fun describe(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        51, 53, 55, 56, 57 -> "Drizzle"
        61, 63, 65, 66, 67 -> "Rain"
        71, 73, 75, 77 -> "Snow"
        80, 81, 82 -> "Showers"
        85, 86 -> "Snow showers"
        95, 96, 99 -> "Thunderstorms"
        else -> "Weather"
    }

    /** Places matching what was typed (Open-Meteo geocoding). Empty when nothing or offline. */
    fun search(query: String): List<WeatherPlace> {
        val q = query.trim().take(80)
        if (q.length < 2) return emptyList()
        val body = get("https://geocoding-api.open-meteo.com/v1/search?count=6&language=en&format=json&name=" +
            URLEncoder.encode(q, "UTF-8")) ?: return emptyList()
        return parsePlaces(body)
    }

    internal fun parsePlaces(body: String): List<WeatherPlace> = try {
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            val lat = o.optDouble("latitude", Double.NaN)
            val lon = o.optDouble("longitude", Double.NaN)
            if (name.isEmpty() || lat.isNaN() || lon.isNaN()) return@mapNotNull null
            val area = listOf(o.optString("admin1"), o.optString("country")).filter { it.isNotBlank() && it != name }
            WeatherPlace((listOf(name) + area).joinToString(", ").take(80), lat, lon)
        }
    } catch (_: Exception) { emptyList() }

    internal fun parseForecast(body: String, place: String, nowMs: Long): Now? = try {
        val o = JSONObject(body)
        val cur = o.getJSONObject("current")
        val t = cur.getDouble("temperature_2m")
        val code = cur.optInt("weather_code", -1)
        val daily = o.optJSONObject("daily")
        val hi = daily?.optJSONArray("temperature_2m_max")?.optDouble(0, Double.NaN)?.takeUnless { it.isNaN() }
        val lo = daily?.optJSONArray("temperature_2m_min")?.optDouble(0, Double.NaN)?.takeUnless { it.isNaN() }
        if (t.isNaN()) null else Now(place, t, code, hi, lo, nowMs)
    } catch (_: Exception) { null }

    private fun key(p: WeatherPlace) = "%.3f,%.3f".format(java.util.Locale.ROOT, p.latitude, p.longitude)

    /** The kept forecast for [place] if it's recent enough to show, without any network. */
    fun kept(context: Context, place: WeatherPlace, nowMs: Long = System.currentTimeMillis()): Now? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(place), null) ?: return null
        val at = raw.substringBefore('\n').toLongOrNull() ?: return null
        if (nowMs - at > SHOW_LIMIT_MS || at > nowMs + 60_000L) return null
        return parseForecast(raw.substringAfter('\n'), place.name, at)
    }

    /** A forecast for [place]: the kept one while fresh, else a new one (kept for next time). */
    fun forecast(context: Context, place: WeatherPlace, nowMs: Long = System.currentTimeMillis()): Now? {
        kept(context, place, nowMs)?.takeIf { nowMs - it.fetchedAtMs < MAX_AGE_MS }?.let { return it }
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${"%.3f".format(java.util.Locale.ROOT, place.latitude)}" +
            "&longitude=${"%.3f".format(java.util.Locale.ROOT, place.longitude)}" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto"
        val body = get(url) ?: return kept(context, place, nowMs)
        val now = parseForecast(body, place.name, nowMs) ?: return kept(context, place, nowMs)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key(place), "$nowMs\n$body").apply()
        return now
    }

    private fun get(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000; c.readTimeout = 8_000
        c.setRequestProperty("User-Agent", "MKTV")
        try {
            if (c.responseCode !in 200..299) null
            else c.inputStream.bufferedReader().use { it.readText().take(64_000) }
        } finally { c.disconnect() }
    } catch (_: Exception) { null }
}
