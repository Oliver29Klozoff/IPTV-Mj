package com.iptvapp.data.local

/** How many Home launches try to finish a first-time setup whose movie or series download failed. */
object FirstSetupRetry {
    const val MAX_TRIES = 3

    /** Failed tries so far after this one, or null when setup is finished (it worked, or gave up). */
    fun next(failed: Boolean, triesBefore: Int): Int? {
        if (!failed) return null
        val tries = triesBefore.coerceAtLeast(0) + 1
        return if (tries >= MAX_TRIES) null else tries
    }
}
