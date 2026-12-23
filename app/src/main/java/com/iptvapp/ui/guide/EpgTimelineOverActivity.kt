package com.iptvapp.ui.guide

/** The Cinematic guide over a channel that is playing: see-through, so that screen stays on under it (GuidePreview). */
class EpgTimelineOverActivity : EpgTimelineActivity(), com.iptvapp.util.ThemeEngine.SeeThrough,
    com.iptvapp.screensaver.ScreensaverGate.Never {
    override val overPlaying get() = true
}
