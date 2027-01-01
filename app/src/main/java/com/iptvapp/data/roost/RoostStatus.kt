package com.iptvapp.data.roost

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** What the saved Roost says right now, for Settings → Roost. */
data class RoostStatus(
    val answer: RoostConnector.Answer,
    /** Which of the two saved addresses answered. Null with one address, when Roost doesn't tell. */
    val away: Boolean? = null,
    /** Streams this login has open. Null where Roost doesn't count them: its service for away always says 0. */
    val inUse: Int? = null,
    val allowed: Int? = null,
    val features: Map<Feature, Support> = emptyMap(),
) {
    enum class Feature(val words: String, val since: Int) {
        SEARCH("Search its whole library", 476),
        PARTS("Show big groups while they load", 476),
        TITLES("Count the titles in each group", 476),
        FREEZES("Try another source when a channel freezes", 76),
        HEADINGS("Tell which provider a group is from", 276),
        NAMES("Give its providers' names", 276),
    }

    enum class Support { YES, TOO_OLD, TURNED_OFF, HOME_ONLY, NOT_HERE }

    val tooOld: List<Feature> get() = features.filterValues { it == Support.TOO_OLD }.keys.toList()

    /** One or two lines: where, how many streams, and what an update of Roost would bring. */
    fun now(): String {
        val first = when (answer) {
            RoostConnector.Answer.OK -> when (away) { true -> "connected, away from home"; false -> "connected at home"; null -> "connected" }
            RoostConnector.Answer.WRONG_LOGIN -> "Roost doesn't accept this username and password"
            RoostConnector.Answer.ACCOUNT_OFF -> "this login is turned off in Roost, or has ended"
            RoostConnector.Answer.NOT_HOME -> "Roost only answers this address at home"
            RoostConnector.Answer.NOT_ROOST -> "something else answers at Roost's address"
            RoostConnector.Answer.NO_ANSWER -> "no answer from Roost"
        }
        val most = allowed?.takeIf { it > 0 }
        val streams = when {
            most == null -> null
            inUse != null -> "$inUse of $most ${if (most == 1) "stream" else "streams"} in use on this login"
            else -> "this login allows $most ${if (most == 1) "stream" else "streams"} at once"
        }
        val update = tooOld.takeIf { it.isNotEmpty() }?.let { "Your Roost needs an update for ${it.size} of the things MKTV can do with it." }
        return listOfNotNull("Now: " + listOfNotNull(first, streams).joinToString(" · "), update).joinToString("\n")
    }

    fun summary(): String = features.values.count { it == Support.YES }.let { if (it == features.size) "All ${features.size} work" else "$it of ${features.size} work here" }

    fun details(): String = features.entries.joinToString("\n\n") { (feature, support) ->
        when (support) {
            Support.YES -> "✓ ${feature.words}"
            Support.TOO_OLD -> "✗ ${feature.words}\nNeeds a Roost newer than build ${feature.since}."
            Support.TURNED_OFF -> "– ${feature.words}\nTurn on provider names in Roost."
            Support.HOME_ONLY -> "– ${feature.words}\nOnly works at home."
            Support.NOT_HERE -> "– ${feature.words}\nNot offered at this address. Roost, or its service for away, may need an update."
        }
    }

    companion object {
        /** [login]: Roost's answer to signing in. [away]: whether the away address gave it; null when there is only one. */
        internal fun of(login: JsonObject, away: Boolean?): RoostStatus {
            val roost = login.get("roost")?.takeIf { it.isJsonObject }?.asJsonObject
            fun listed(key: String) = (roost?.get(key) as? JsonArray)?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString }?.toSet().orEmpty()
            // Roost itself, not its service for away, which can't tell devices apart. A VPN home is Roost itself too.
            val itself = roost?.get("device")?.toString() == "true" || away == false
            val report = listed("report"); val groups = listed("groups"); val library = listed("library")
            fun library(name: String) = when { name in library -> Support.YES; itself -> Support.TOO_OLD; else -> Support.NOT_HERE }
            fun home(there: Boolean, otherwise: Support = Support.TOO_OLD) = when { there -> Support.YES; itself -> otherwise; away == true || roost != null -> Support.HOME_ONLY; else -> Support.NOT_HERE }
            val user = login.get("user_info")?.takeIf { it.isJsonObject }?.asJsonObject
            fun number(key: String) = user?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull()
            return RoostStatus(
                RoostConnector.Answer.OK, away,
                inUse = number("active_cons").takeIf { itself }, allowed = number("max_connections"),
                features = linkedMapOf(
                    Feature.SEARCH to library("search"), Feature.PARTS to library("parts"), Feature.TITLES to library("titles"),
                    Feature.FREEZES to home("frozen" in report),
                    Feature.HEADINGS to home("roost_source" in groups),
                    Feature.NAMES to home("roost_source_name" in groups, if ("roost_source" in groups) Support.TURNED_OFF else Support.TOO_OLD),
                ),
            )
        }
    }
}
