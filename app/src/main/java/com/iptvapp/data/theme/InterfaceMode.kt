package com.iptvapp.data.theme

import androidx.annotation.StringRes
import com.iptvapp.R

/**
 * Personalize MKTV → Interface: how MKTV looks and is laid out, for one profile. Only this choice
 * is saved; everything customized (rows, sidebar, card size, theme, accent, hidden items) belongs
 * to both and stays as it is when switching either way.
 */
enum class InterfaceMode(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val descRes: Int,
    /** The accent until someone picks their own. */
    val defaultAccent: String,
) {
    /** MKTV as it has always been. The default, and what any unreadable value means. */
    CLASSIC("classic", R.string.interface_classic, R.string.interface_classic_desc, "#06B6D4"),

    /** Big artwork, a bar along the top, dark graphite and mint. */
    CINEMATIC("cinematic", R.string.interface_cinematic, R.string.interface_cinematic_desc, "#7CF0C6");

    companion object {
        fun fromId(id: String?): InterfaceMode = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}
