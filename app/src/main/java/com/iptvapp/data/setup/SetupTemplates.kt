package com.iptvapp.data.setup

import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.home.PersonaPresets
import com.iptvapp.data.home.TvSidebar
import com.iptvapp.data.home.ViewingPersona
import java.io.File

/**
 * Saved Setup Profiles (reusable, credential-free templates) on this device, as setup files in
 * files/setup/templates. A template never holds provider tags or watch progress: it is checked by
 * [SetupCodec] on the way in and out like any setup from elsewhere.
 */
class SetupTemplateStore(private val dir: File) {
    companion object {
        const val MAX_TEMPLATES = 30
    }

    private fun file(id: String) = File(dir, "$id.json")

    @Synchronized
    fun all(): List<SetupPackage> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { f -> runCatching { SetupCodec.decode(f.readText()) }.getOrNull()?.takeIf { it.kind == SetupKind.TEMPLATE } }
        .sortedBy { it.name.lowercase() }

    @Synchronized
    fun get(id: String): SetupPackage? = file(id).takeIf { it.exists() }?.let { f ->
        runCatching { SetupCodec.decode(f.readText()) }.getOrNull()?.takeIf { it.kind == SetupKind.TEMPLATE }
    }

    /** Saves [p] as a template (a personal copy becomes one: tags and progress dropped). False when full. */
    @Synchronized
    fun save(p: SetupPackage): Boolean {
        val t = asTemplate(p)
        if (!file(t.id).exists() && all().size >= MAX_TEMPLATES) return false
        dir.mkdirs()
        SetupFiles.writeAtomically(file(t.id), SetupCodec.encode(t).toString())
        return true
    }

    @Synchronized
    fun delete(id: String): Boolean = file(id).delete()

    fun rename(id: String, name: String): SetupPackage? {
        val p = get(id) ?: return null
        val clean = SetupText.clean(name, SetupCodec.MAX_SETUP_NAME).takeIf { it.isNotEmpty() && !SetupText.looksLikeLink(it) } ?: return null
        return p.copy(name = clean).also { save(it) }
    }

    /** Keeps only [sections] of template [id] (what it carries can be narrowed, never widened here). */
    fun keepSections(id: String, sections: Set<SetupSection>): SetupPackage? {
        val p = get(id) ?: return null
        return narrow(p, sections).also { save(it) }
    }

    fun duplicate(id: String): SetupPackage? {
        val p = get(id) ?: return null
        val copy = p.copy(id = SetupFiles.newId(), name = SetupText.clean(p.name.take(SetupCodec.MAX_SETUP_NAME - 7) + " (copy)", SetupCodec.MAX_SETUP_NAME),
            createdAtMs = System.currentTimeMillis())
        return if (save(copy)) copy else null
    }
}

/** A setup as a template: no provider tags, no progress, read back through the codec. */
fun asTemplate(p: SetupPackage): SetupPackage {
    val t = p.copy(
        kind = SetupKind.TEMPLATE, tagKey = "", providers = emptyMap(),
        sections = p.sections - SetupSection.PROGRESS, progress = emptyList(),
        favorites = p.favorites.map { it.copy(provider = "") }, numbers = p.numbers.map { it.copy(provider = "") },
    )
    return SetupCodec.decode(SetupCodec.encode(t))
}

/** [p] with only [sections] (and their data). */
fun narrow(p: SetupPackage, sections: Set<SetupSection>): SetupPackage {
    val keep = p.sections intersect sections
    return SetupCodec.decode(SetupCodec.encode(p.copy(sections = keep, settings = p.settings.filterKeys { SetupSettings.byKey[it]?.section in keep })))
}

/** Ready-made Setup Profiles, made only of settings MKTV already has. */
object SetupPresets {
    enum class Preset(val title: String, val blurb: String) {
        SIMPLE_TV("Simple TV", "Big text, high-contrast focus, longer on-screen controls and the Classic Cable Home"),
        MOVIE_LOVER("Movie Lover", "Cinema Hub Home, movie previews and play-next for series"),
        SPORTS_FAN("Sports Fan", "Sports Bar Home, live scores and duplicate channels combined"),
    }

    fun build(preset: Preset, sourceName: String, appVersion: Int, nowMs: Long = System.currentTimeMillis()): SetupPackage {
        val settings = LinkedHashMap<String, Any>()
        fun persona(p: ViewingPersona) {
            val preset0 = PersonaPresets.get(p) ?: return
            settings["home_persona_tv"] = p.id
            settings["home_persona_phone"] = p.id
            settings["home_layout_tv"] = HomeLayout.toJson(PersonaPresets.layout(HomeLayout.default(), preset0, true))
            settings["home_layout_phone"] = HomeLayout.toJson(PersonaPresets.layout(HomeLayout.default(), preset0, false))
            settings["tv_sidebar_config"] = TvSidebar.toJson(PersonaPresets.sidebar(preset0))
            settings["tv_home_mini_player_mode"] = preset0.miniMode.key
        }
        when (preset) {
            Preset.SIMPLE_TV -> {
                persona(ViewingPersona.CLASSIC_CABLE)
                settings["accessibility_senior_mode_enabled"] = true
                settings["accessibility_font_scale"] = 1.3
                settings["accessibility_extended_osd_timeout"] = true
                settings["accessibility_high_contrast_focus"] = true
                settings["show_providers"] = false
            }
            Preset.MOVIE_LOVER -> {
                persona(ViewingPersona.CINEMA_HUB)
                settings["show_movies"] = true
                settings["show_series"] = true
                settings["vod_auto_preview_enabled"] = true
                settings["autoplay_next_episode_enabled"] = true
            }
            Preset.SPORTS_FAN -> {
                persona(ViewingPersona.SPORTS_BAR)
                settings["live_scores"] = true
                settings["combine_duplicates"] = true
            }
        }
        val accepted = settings.mapNotNull { (k, v) -> SetupSettings.byKey[k]?.let { s -> SetupSettings.accept(s, v)?.let { k to it } } }.toMap()
        val sections = accepted.keys.mapNotNull { SetupSettings.byKey[it]?.section }.toSet()
        return SetupCodec.decode(
            SetupCodec.encode(
                SetupPackage(
                    id = SetupFiles.newId(), kind = SetupKind.TEMPLATE, name = preset.title, createdAtMs = nowMs,
                    sourceName = sourceName, sourceTv = false, appVersion = appVersion, sections = sections, settings = accepted,
                )
            )
        )
    }
}
