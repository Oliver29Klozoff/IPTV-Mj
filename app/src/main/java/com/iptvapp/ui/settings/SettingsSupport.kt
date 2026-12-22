package com.iptvapp.ui.settings

/**
 * Which Settings controls do something on this device. A control that can't is hidden, and Find in
 * Settings skips hidden controls, so the tabs and search always agree. Saved values are kept either
 * way (hiding never changes a setting).
 */
object SettingsSupport {
    /** UpdateChecker only installs without the prompt on Android 12 (API 31) and later. */
    fun silentSelfUpdate(sdk: Int): Boolean = sdk >= 31

    /**
     * PlayerActivity enters picture-in-picture only on Android 8+ and never on a TV or large screen
     * (a remote has no way out of it), so the switch does nothing there.
     */
    fun pictureInPicture(sdk: Int, largeScreen: Boolean): Boolean = sdk >= 26 && !largeScreen
}
