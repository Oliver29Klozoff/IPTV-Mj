package com.iptvapp.data.moviechannels

import java.time.LocalDate
import java.time.Month

/**
 * Genre channels for Movie Channels: Action, Horror, Thriller and so on, each made from every
 * movie category whose name says that genre ("|EN| ACTION/THRILLER" feeds both Action and
 * Thriller). Movies carry no genre of their own in the catalog, so the category name is what
 * there is to go on.
 *
 * Christmas is the exception: it also picks holiday films out of every category by title, and
 * it's only on air in the holiday season ([inHolidaySeason]).
 */
object MovieGenres {

    data class Genre(val id: String, val name: String, val category: Regex)

    const val CHRISTMAS = "christmas"
    /** The Christmas Classics channel's key; it sits in the Christmas tab. */
    const val CHRISTMAS_CLASSICS_KEY = "g:christmas-classics"

    private fun words(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** In channel order. */
    val ALL: List<Genre> = listOf(
        Genre(CHRISTMAS, "Christmas", words("""\b(christmas|xmas|x-mas|holidays?)\b""")),
        Genre("action", "Action", words("""\baction\b""")),
        Genre("thriller", "Thriller", words("""\b(thrillers?|suspense)\b""")),
        Genre("horror", "Horror", words("""\b(horror|scary|slasher)\b""")),
        Genre("comedy", "Comedy", words("""\b(comed(y|ies)|stand[- ]?up)\b""")),
        Genre("drama", "Drama", words("""\bdramas?\b""")),
        Genre("scifi", "Sci-Fi", words("""\b(sci[- ]?fi|science fiction)\b""")),
        Genre("fantasy", "Fantasy", words("""\bfantasy\b""")),
        Genre("crime", "Crime", words("""\b(crime|mafia|gangsters?|heist)\b""")),
        Genre("mystery", "Mystery", words("""\bmyster(y|ies)\b""")),
        Genre("romance", "Romance", words("""\b(romance|romantic|rom[- ]?com)\b""")),
        Genre("adventure", "Adventure", words("""\badventures?\b""")),
        Genre("family", "Family & Kids", words("""\b(family|kids|children|disney|pixar)\b""")),
        Genre("animation", "Animation", words("""\b(animat(ed|ion)|anime|cartoons?)\b""")),
        Genre("documentary", "Documentary", words("""\b(documentar(y|ies)|docu(s|mentaries)?)\b""")),
        Genre("western", "Western", words("""\bwesterns?\b""")),
        Genre("war", "War", words("""\b(war|military)\b""")),
        Genre("classics", "Classics", words("""\bclassics?\b""")),
        Genre("faith", "Faith", words("""\b(biblical|religious|faith|christian)\b""")),
    )

    fun byId(id: String): Genre? = ALL.firstOrNull { it.id == id }

    private val holidayTitle = words(
        """\b(christmas|xmas|x-mas|santa|grinch|mistletoe|nutcracker|scrooge|reindeer|sleigh|krampus|""" +
            """yule(tide)?|noel|jingle|north pole|elf|polar express|home alone|holidays?|snowman|frosty|nativity)\b"""
    )

    /**
     * The database's rough first cut for holiday films (any name containing one of these), which
     * [isHolidayTitle] and [isChristmasClassic] narrow down. The last few are classics whose titles
     * don't say Christmas.
     */
    val HOLIDAY_SEARCH_WORDS: List<String> = listOf(
        "christmas", "xmas", "x-mas", "santa", "grinch", "mistletoe", "nutcracker", "scrooge", "reindeer",
        "sleigh", "krampus", "yule", "noel", "jingle", "north pole", "elf", "polar express", "home alone",
        "holiday", "snowman", "frosty", "nativity",
        "wonderful life", "miracle on 34th", "love actually", "gremlins", "claus", "klaus", "die hard",
    )

    /** Whether a movie's title says it's a holiday film. */
    fun isHolidayTitle(name: String): Boolean =
        holidayTitle.containsMatchIn(name) || isChristmasClassic(name) || matchesList(name, otherHolidayFilms)

    /** Every listed film, classics or not (a test checks the database search reaches each). */
    internal val listedFilms: Set<String> get() = classics + otherHolidayFilms

    /** One set of Christmas Classics channels: [sisters] channels playing [films] on different rotations. */
    data class ClassicGroup(val sisters: Int, val films: Set<String>)

    /**
     * The Christmas Classics channels, in channel order, as the owner laid them out. Films are bare
     * titles (no punctuation or spaces, see [classicKey]). A provider title matches on its whole
     * name, or a numbered sequel on the part before its subtitle ("Home Alone 2: Lost in New York").
     */
    private val homeAloneElfSantaVacation = setOf(
        "homealone", "homealone2", "homealone2lostinnewyork",
        "elf",
        "thesantaclause", "santaclause", "thesantaclause2", "thesantaclause3", "thesantaclause3theescapeclause",
        "christmasvacation", "nationallampoonschristmasvacation",
    )
    private val gremlinsDieHardSpecials = setOf(
        "gremlins", "diehard", "badsanta",
        "rudolphtherednosedreindeer", "frostythesnowman", "acharliebrownchristmas",
    )

    val CLASSIC_GROUPS: List<ClassicGroup> = listOf(
        // Classics 1-4: Home Alone, Elf, Santa Clause, Vacation, on four rotations.
        ClassicGroup(4, homeAloneElfSantaVacation),
        // Classics 5 and 6: Gremlins, Die Hard, Bad Santa and the specials.
        ClassicGroup(2, gremlinsDieHardSpecials),
        // Classics 7: the Grinch, every version.
        ClassicGroup(1, setOf("howthegrinchstolechristmas", "drseusshowthegrinchstolechristmas", "thegrinch", "drseussthegrinch")),
        // Classics 8: the rest.
        ClassicGroup(1, setOf(
            "achristmasstory", "scrooge", "themuppetchristmascarol", "christmaswiththekranks", "santaclausthemovie",
        )),
    )

    /** Every Christmas Classics film. */
    internal val classics: Set<String> = CLASSIC_GROUPS.flatMap { it.films }.toSet()

    /** Whether [name] is one of group [group]'s films (a film can be in more than one group). */
    fun inClassicGroup(name: String, group: Int): Boolean =
        CLASSIC_GROUPS.getOrNull(group)?.let { matchesList(name, it.films) } == true

    /**
     * Christmas films whose titles don't say so, taken off Christmas Classics at the owner's
     * request: the Christmas channel still plays them.
     */
    private val otherHolidayFilms: Set<String> = setOf(
        "thepolarexpress", "polarexpress", "miracleon34thstreet", "itsawonderfullife", "whitechristmas",
        "holidayinn", "thenightmarebeforechristmas", "timburtonsthenightmarebeforechristmas", "jinglealltheway",
        "loveactually", "theholiday", "fourchristmases", "fredclaus", "arthurchristmas", "klaus",
        "scrooged", "achristmascarol", "disneysachristmascarol",
    )

    // "|EN| ", "EN - ", "US: " and the like in front of a provider title.
    // Only a known code without the pipes: "Elf - 2003" must keep its title.
    private val languageTag = Regex("""^\s*(\|\s*[A-Za-z]{2,3}\s*\||(EN|ENG|US|USA|UK|CA|AU)\s*[|:-])\s*""", RegexOption.IGNORE_CASE)
    private val subtitle = Regex("""\s*(:|\s-\s).*$""")
    private val qualityAndYear = Regex("""\b((19|20)\d{2}|4k|uhd|fhd|hd|sd|\d{3,4}p|hdr|remastered|extended)\b""", RegexOption.IGNORE_CASE)

    /** [name] without a provider language tag in front ("|EN| Elf (2003)" is "Elf (2003)"). */
    fun withoutLanguageTag(name: String): String = name.replace(languageTag, "").trim()

    /** [name] as the classics list spells titles: lowercase letters and digits only. */
    internal fun classicKey(name: String): String =
        com.iptvapp.util.MovieSearch.compact(name.replace(qualityAndYear, " "))

    /** Whether [name] is one of the well-known Christmas films (Christmas Classics plays only these). */
    fun isChristmasClassic(name: String): Boolean = matchesList(name, classics)

    private fun matchesList(name: String, list: Set<String>): Boolean {
        val bare = name.replace(languageTag, "")
        if (classicKey(bare) in list) return true
        // A subtitle only for a numbered sequel ("Home Alone 2: Lost in New York"): "Home Alone:
        // The Holiday Heist" is a later, different film.
        val main = classicKey(bare.replace(subtitle, ""))
        return main.lastOrNull()?.isDigit() == true && main in list
    }

    /** November 1 through January 6. */
    fun inHolidaySeason(date: LocalDate): Boolean =
        date.month == Month.NOVEMBER || date.month == Month.DECEMBER ||
            (date.month == Month.JANUARY && date.dayOfMonth <= 6)

    /** The genres [categoryName] belongs to (Christmas included; whether it's in season is the caller's call). */
    fun genresOf(categoryName: String): List<Genre> = ALL.filter { it.category.containsMatchIn(categoryName) }

    private val year = Regex("""\b(19|20)\d{2}\b""")

    /**
     * What makes two catalog entries the same film: the bare title plus its release year, so an
     * HD and a 4K copy match but "Halloween (1978)" and "Halloween (2018)" don't. Empty when the
     * title has no words.
     */
    fun sameFilmKey(name: String): String {
        val title = com.iptvapp.util.MovieSearch.compact(name)
        if (title.isEmpty()) return ""
        return title + "|" + (year.findAll(name).lastOrNull()?.value ?: "")
    }

    /** Whether [categoryName] is a 4K copy of something (pooled copies prefer the HD one). */
    fun is4k(categoryName: String): Boolean = Regex("""\b(4k|uhd)\b""", RegexOption.IGNORE_CASE).containsMatchIn(categoryName)
}
