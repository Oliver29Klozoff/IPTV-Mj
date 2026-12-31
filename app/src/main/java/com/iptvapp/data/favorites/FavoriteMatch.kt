package com.iptvapp.data.favorites

import com.iptvapp.util.ChannelNameMatcher
import com.iptvapp.util.SmartChannels
import java.text.Normalizer
import java.util.Locale

/**
 * Finds a favorite channel in another provider's list by name. Providers share no channel ids, so
 * the name, its country (from the name or its group) and the guide id are all there is to go on.
 * [Verdict.SURE] is only for what is plainly the same channel; anything else is for the person.
 */
object FavoriteMatch {
    enum class Verdict { SURE, CHECK, NONE }

    data class Channel(
        val streamId: Int,
        val name: String,
        val category: String? = null,
        val epgId: String? = null,
        val num: Int = 0,
        /** The provider it came from, when a server joins several (Roost). */
        val provider: String? = null,
    )

    data class Result(val verdict: Verdict, /** Best first. */ val options: List<Channel>)

    const val MAX_OPTIONS = 25

    private val PREFIX = Regex("""^[^\p{L}\p{N}]*([A-Za-z]{2,3})\s*[^\p{L}\p{N}\s&'’.+]+\s*(?=\S)""")
    private val FIRST_WORD = Regex("""^[^\p{L}\p{N}]*(USA|US|UK)\b""", RegexOption.IGNORE_CASE)
    private val SEPARATORS = Regex("""[|:\-]+""")
    private val MORE_QUALITY = Regex("""\b(RAW|HDR|8K|720P|[56]0\s?FPS)\b""", RegexOption.IGNORE_CASE)
    // Real country codes only: "HBO - East" and "CBS - East" must not both become "East".
    private val COUNTRIES = Locale.getISOCountries().toSet() + setOf("USA", "UK", "EN") - setOf("TV", "SD")

    /** "ᴴᴰ" and "ＥＳＰＮ" are written with their own letters. */
    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim()

    private fun prefixCountry(plain: String): String? =
        PREFIX.find(plain)?.groupValues?.get(1)?.uppercase(Locale.US)?.takeIf { it in COUNTRIES }

    private fun canonical(code: String) = when (code) { "USA" -> "US"; "UK" -> "GB"; else -> code }

    /** The name without its country prefix, quality and punctuation. */
    fun key(name: String): String {
        val p = plain(name)
        val rest = if (prefixCountry(p) != null) PREFIX.replaceFirst(p, "") else p
        return ChannelNameMatcher.normalize(MORE_QUALITY.replace(SEPARATORS.replace(rest, " "), " "))
            .ifEmpty { "=" + p.lowercase(Locale.US) }
    }

    /** The country in the name, else in its group's; "" when neither says. */
    fun country(name: String, category: String?): String {
        prefixCountry(plain(name))?.let { return canonical(it) }
        val group = plain(category.orEmpty())
        return (prefixCountry(group) ?: FIRST_WORD.find(group)?.groupValues?.get(1)?.uppercase(Locale.US))?.let(::canonical).orEmpty()
    }

    fun epg(id: String?): String? = id?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }

    /** [favorite] among [candidates]: those sharing its [key] or guide id. [from] is its provider's name. */
    fun match(favorite: Channel, from: String, candidates: Collection<Channel>): Result {
        val key = key(favorite.name)
        val country = country(favorite.name, favorite.category)
        val guide = epg(favorite.epgId)
        val group = favorite.category.letters()
        val quality = SmartChannels.traits(plain(favorite.name)).quality

        class Scored(val c: Channel) {
            val sameKey = key(c.name) == key
            val sameName = plain(c.name).equals(plain(favorite.name), ignoreCase = true)
            val sameGuide = guide != null && epg(c.epgId) == guide
            val sameGroup = group.length >= 3 && c.category.letters().endsWith(group)
            val theirs = country(c.name, c.category)
            val conflict = country.isNotEmpty() && theirs.isNotEmpty() && country != theirs
            val fromSame = c.provider.letters().let { it.isNotEmpty() && it == from.letters() }
            val sameQuality = SmartChannels.traits(plain(c.name)).quality == quality
        }
        val all = candidates.map { Scored(it) }.filter { it.sameKey || it.sameGuide }
        val named = all.count { it.sameKey }
        // Copies in other qualities or from other providers are one channel. The same name in several
        // groups, or with several guides in one provider's group, may be several: each city's ABC.
        val alike = all.filter { it.sameKey && !it.conflict }
        val several = alike.distinctBy { it.c.category.letters() }.size > 1
        fun guides(s: Scored) = alike.filter { it.c.provider == s.c.provider && it.c.category == s.c.category }.mapNotNull { epg(it.c.epgId) }.distinct().size
        fun sure(s: Scored) = s.sameKey && !s.conflict && when {
            s.sameGuide -> true
            guides(s) > 1 -> false
            s.sameGroup -> true
            country.isEmpty() && s.theirs.isEmpty() -> named == 1
            country == s.theirs -> !several
            else -> s.sameName && named == 1
        }
        val ranked = all.sortedWith(
            compareByDescending<Scored> { sure(it) }.thenByDescending { it.sameKey }.thenBy { it.conflict }
                .thenByDescending { it.fromSame }.thenByDescending { it.sameName }.thenByDescending { it.sameGroup }
                .thenByDescending { it.sameGuide }.thenByDescending { it.sameQuality }.thenBy { it.c.num }.thenBy { it.c.streamId },
        )
        val verdict = when {
            ranked.isEmpty() -> Verdict.NONE
            sure(ranked.first()) -> Verdict.SURE
            else -> Verdict.CHECK
        }
        return Result(verdict, ranked.take(MAX_OPTIONS).map { it.c })
    }

    private fun String?.letters() = plain(orEmpty()).lowercase(Locale.US).filter { it.isLetterOrDigit() }
}
