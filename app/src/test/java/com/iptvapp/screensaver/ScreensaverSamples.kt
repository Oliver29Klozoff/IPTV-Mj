package com.iptvapp.screensaver

/** A believable library for tests and screenshots (titles are generic, no real artwork). */
object ScreensaverSamples {

    val settings = ScreensaverSettings(enabled = true, weatherPlace = WeatherPlace("Springfield, Illinois", 39.8, -89.6),
        night = NightMode.OFF, animation = AnimationSpeed.OFF)

    fun snapshot(now: Long = System.currentTimeMillis()): ScreensaverSnapshot {
        val hour = 3_600_000L
        val start = now - 20 * 60_000L
        fun prog(t: String, s: Long, len: Long = hour, d: String = "") = SsProgram(t, d, s, s + len)
        return ScreensaverSnapshot(
            features = listOf(
                SsFeature(SsKind.MOVIE, 1, "Midnight Harbor", 1994, listOf("Crime", "Drama"), 8.1,
                    "A retired harbor pilot is pulled back for one last night run when a container ship goes dark off the coast.", null),
                SsFeature(SsKind.SERIES, 2, "The Long Field", 2011, listOf("Drama"), 7.6, "Three generations keep a family farm going.", null),
                SsFeature(SsKind.MOVIE, 3, "Signal Lost", 2003, listOf("Sci-Fi"), null, null, null),
            ),
            channels = listOf(
                SsChannel(101, "Metro News", null, prog("Evening Report", start, d = "Headlines, weather and sport from around the region."), prog("Late Desk", start + hour)),
                SsChannel(102, "Classic Movies", null, prog("Saturday Matinee", start - hour, 2 * hour), prog("Night Owl Theater", start + hour)),
                SsChannel(103, "Sports One", null, prog("College Hoops: State vs Tech", start, 2 * hour), null),
            ),
            resume = listOf(SsResume(SsKind.MOVIE, 4, "River Road", null, 0.42f, 3_000_000L),
                SsResume(SsKind.SERIES, 5, "Harbor Lights", null, 0.7f, 900_000L, season = 2, episode = 4)),
            sports = listOf(SsSports("NBA", "Lakers at Celtics", now + 2 * hour, now + 4 * hour, "Sports One", 103, -1),
                SsSports("NHL", "Bruins at Rangers", now - 10 * 60_000L, now + hour, "Metro Sports", 104, -1)),
            scores = listOf(SsScore("NHL", "BOS 2  ·  NYR 1", "2nd 08:14", true), SsScore("NFL", "KC 24  ·  BUF 21", "Final", false)),
            weather = ScreensaverWeather.Now("Springfield, Illinois", 4.0, 2, 7.0, -2.0, now),
            weatherState = WeatherState.OK,
            loadedAtMs = now,
        )
    }
}
