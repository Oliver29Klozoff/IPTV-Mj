package com.iptvapp.util

import android.content.Context
import android.content.res.Configuration

/** What a screen's resources are built from: Settings → Accessibility → Text size, and the Cinematic interface. */
object AccessibilityContextWrapper {

    /**
     * [base] with its font scale times [scaleMultiplier] (on top of the device's own setting).
     * Every text size in the app is in sp, so this reaches all of it. 1.0 returns [base] itself.
     *
     * [cinematic]: the screen's colours, shapes and layouts come from the res/…-mcc862 folders
     * where there is one, and from Classic's where there isn't. 862 is no country's phone code, so
     * nothing else ever picks those folders; Classic's resources aren't touched.
     *
     * [phone]: with [cinematic], the res/…-mcc862-mnc862 folders come first: layouts for a phone in
     * the hand, which a TV or a car box in Cinematic never picks up (CinePhone).
     */
    fun wrap(base: Context, scaleMultiplier: Float, cinematic: Boolean = false, phone: Boolean = false): Context {
        if (scaleMultiplier == 1.0f && !cinematic) return base
        // Only what is ours: a copy of everything would also hold a turned screen to its old shape.
        val config = Configuration()
        config.fontScale = base.resources.configuration.fontScale * scaleMultiplier
        if (cinematic) {
            config.mcc = CINEMATIC_MCC
            if (phone) config.mnc = PHONE_MNC
        }
        return base.createConfigurationContext(config)
    }

    /** Built as Cinematic (a screen opened before a switch stays as it was until it is rebuilt). */
    fun isCinematic(context: Context): Boolean = context.resources.configuration.mcc == CINEMATIC_MCC

    /** Built as Cinematic for a phone. */
    fun isCinePhone(context: Context): Boolean = context.resources.configuration.let { it.mcc == CINEMATIC_MCC && it.mnc == PHONE_MNC }

    const val CINEMATIC_MCC = 862
    const val PHONE_MNC = 862
}
