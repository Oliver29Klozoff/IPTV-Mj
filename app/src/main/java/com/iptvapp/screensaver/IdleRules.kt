package com.iptvapp.screensaver

/** Why the screensaver can't start by itself right now. */
enum class IdleBlock {
    /** Settings → Interactive Screensaver → Start by itself is off. */
    TURNED_OFF,
    /** No MKTV screen is in front (MKTV is in the background or closing). */
    NOT_IN_FRONT,
    /** The screen in front plays video, logs in, or is the screensaver itself. */
    SCREEN_SAYS_NO,
    /** Video or audio is playing (the TV Home mini player, a preview, anything). */
    PLAYING,
    /** Someone is helping through Family Support (and maybe controlling MKTV). */
    SUPPORT,
    /** A dialog, menu or keyboard has focus. */
    DIALOG,
    /** Android says this is a car; it never starts by itself there. */
    CAR,
}

/** What the idle check knows at one moment. */
data class IdleFacts(
    val nowMs: Long,
    val lastInputMs: Long,
    val inFront: Boolean,
    val screenAllows: Boolean,
    val playing: Boolean,
    val support: Boolean,
    val windowFocused: Boolean,
    val car: Boolean,
)

/**
 * When the screensaver starts by itself: only when the person turned that on, after the chosen
 * minutes with no key or touch, on an MKTV screen that isn't playing anything, with no dialog
 * open and no Family Support session. Each check is listed in [blocks] so tests and the settings
 * screen can say exactly why.
 */
object IdleRules {

    fun blocks(settings: ScreensaverSettings, f: IdleFacts): List<IdleBlock> = buildList {
        if (!settings.enabled) add(IdleBlock.TURNED_OFF)
        if (!f.inFront) add(IdleBlock.NOT_IN_FRONT)
        if (!f.screenAllows) add(IdleBlock.SCREEN_SAYS_NO)
        if (f.playing) add(IdleBlock.PLAYING)
        if (f.support) add(IdleBlock.SUPPORT)
        if (!f.windowFocused) add(IdleBlock.DIALOG)
        if (f.car) add(IdleBlock.CAR)
    }

    fun idleMs(settings: ScreensaverSettings): Long = settings.idleMinutes * 60_000L

    /** True when it's time to start. Any key or touch moves [IdleFacts.lastInputMs] and starts the wait again. */
    fun shouldStart(settings: ScreensaverSettings, f: IdleFacts): Boolean =
        blocks(settings, f).isEmpty() && f.nowMs - f.lastInputMs >= idleMs(settings)

    /** How long until the next check is worth doing (never under a second, never over a minute). */
    fun nextCheckMs(settings: ScreensaverSettings, f: IdleFacts): Long {
        val left = idleMs(settings) - (f.nowMs - f.lastInputMs)
        return left.coerceIn(1_000L, 60_000L)
    }
}

/**
 * Burn-in care for a screen that can sit for hours: nothing bright stays on the same pixels, the
 * picture dims the longer it runs, and night mode keeps it low. Pure maths, so it's tested.
 */
object DisplayCare {

    /** How far (in dp) the content wanders from centre. */
    const val DRIFT_DP = 18
    /** One full lap of the wander. */
    const val DRIFT_LAP_MS = 12 * 60_000L
    /** After this long the picture starts to dim… */
    const val DIM_AFTER_MS = 20 * 60_000L
    /** …reaching [DIM_FLOOR] of its brightness here. */
    const val DIM_FULL_MS = 60 * 60_000L
    const val DIM_FLOOR = 0.45f
    /** Night mode's ceiling. */
    const val NIGHT_LEVEL = 0.35f
    /** The screen may sleep by Android's own settings once the screensaver has run this long. */
    const val STAY_AWAKE_MS = 60 * 60_000L

    /** The content's offset in dp at [elapsedMs]: a slow ellipse, never resting on one spot. */
    fun drift(elapsedMs: Long, speed: Float = 1f): Pair<Float, Float> {
        val lap = if (speed <= 0f) DRIFT_LAP_MS * 4 else (DRIFT_LAP_MS * speed).toLong()
        val a = 2.0 * Math.PI * ((elapsedMs % lap).toDouble() / lap)
        return (DRIFT_DP * Math.cos(a)).toFloat() to (DRIFT_DP * 0.6 * Math.sin(2 * a)).toFloat()
    }

    fun isNight(night: NightMode, hourOfDay: Int): Boolean = when (night) {
        NightMode.OFF -> false
        NightMode.ON -> true
        NightMode.AUTO -> hourOfDay >= 22 || hourOfDay < 6
    }

    /** How bright the picture is (0–1): the chosen brightness, lowered at night and after long runs. */
    fun level(settings: ScreensaverSettings, elapsedMs: Long, hourOfDay: Int): Float {
        var level = settings.brightness.coerceIn(20, 100) / 100f
        if (isNight(settings.night, hourOfDay)) level = minOf(level, NIGHT_LEVEL)
        if (elapsedMs > DIM_AFTER_MS) {
            val t = ((elapsedMs - DIM_AFTER_MS).toFloat() / (DIM_FULL_MS - DIM_AFTER_MS)).coerceIn(0f, 1f)
            level *= 1f - (1f - DIM_FLOOR) * t
        }
        return level.coerceIn(0.1f, 1f)
    }

    /** Whether the screensaver still asks the screen to stay on; after that Android's sleep applies. */
    fun keepAwake(elapsedMs: Long): Boolean = elapsedMs < STAY_AWAKE_MS
}
