package com.iptvapp.data.moviechannels

/**
 * Starting points for a Smart Channel. Each is only a set of rules to start from: every part can
 * be changed before saving. None of them is a fixed list of films.
 */
object SmartPresets {

    enum class Ask { NOTHING, ACTOR, DIRECTOR, DECADE }

    data class Preset(val id: String, val name: String, val blurb: String, val ask: Ask, val rules: (currentYear: Int) -> SmartRules)

    val ALL: List<Preset> = listOf(
        Preset("actor", "Actor Spotlight", "Every movie with an actor you choose", Ask.ACTOR) { SmartRules(preset = "actor") },
        Preset("director", "Director Spotlight", "Every movie by a director you choose", Ask.DIRECTOR) { SmartRules(preset = "director") },
        Preset("decade", "Decade Favorites", "Movies from the decades you pick", Ask.DECADE) { SmartRules(preset = "decade") },
        Preset("action-classics", "Action Classics", "Action movies from before 2000", Ask.NOTHING) {
            SmartRules(genres = listOf("action"), maxYear = 1999, preset = "action-classics")
        },
        Preset("comedy", "Comedy Favorites", "Comedies rated 6.5 or higher", Ask.NOTHING) {
            SmartRules(genres = listOf("comedy"), minRating = 6.5, preset = "comedy")
        },
        Preset("family", "Family Movie Night", "Family, kids' and animated movies", Ask.NOTHING) {
            SmartRules(genres = listOf("family", "animation"), excludeGenres = listOf("horror"), preset = "family")
        },
        Preset("horror", "Horror Marathon", "Horror movies around the clock", Ask.NOTHING) {
            SmartRules(genres = listOf("horror"), preset = "horror")
        },
        Preset("top-rated", "Highly Rated Movies", "Anything rated 7.5 or higher", Ask.NOTHING) {
            SmartRules(minRating = 7.5, preset = "top-rated")
        },
        Preset("recent", "Recent Releases", "Movies from the last two years", Ask.NOTHING) { year ->
            SmartRules(minYear = year - 2, preset = "recent")
        },
        Preset("custom", "Custom Combination", "Start empty and choose everything yourself", Ask.NOTHING) { SmartRules(preset = "custom") },
    )

    fun byId(id: String): Preset? = ALL.firstOrNull { it.id == id }
}
