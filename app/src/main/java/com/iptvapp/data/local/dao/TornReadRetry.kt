package com.iptvapp.data.local.dao

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/**
 * Re-runs a large catalog query whose read was torn by a concurrent write.
 *
 * A result this size spans several cursor windows, and Android re-runs the query for each window.
 * When a refresh deletes rows between two windows, the later window comes back short and the read
 * throws "Couldn't read row N, col M from CursorWindow" — which crashed the app from whichever
 * screen was collecting the list (a 100k-movie refresh that removed titles did it every time).
 * Reading again once the writes settle gives a consistent list. A read transaction would also
 * prevent the tear, but with the framework SQLite driver it holds the one primary connection and
 * stalls the refresh's writes for the length of every 100k-row read.
 *
 * Only that exact error is retried, a bounded number of times; anything else, or a cursor that
 * keeps failing (a single row too large for a window would fail the same way every time), is
 * rethrown as before.
 */
internal fun <T> Flow<T>.retryOnTornRead(maxAttempts: Long = 8): Flow<T> = retryWhen { cause, attempt ->
    if (attempt >= maxAttempts || !isTornRead(cause)) return@retryWhen false
    delay(minOf(4_000L, 250L shl attempt.toInt()))
    true
}

/** The same for a list that is read once. Inside a transaction nothing can tear, so nothing is read twice. */
internal suspend fun <T> rereadIfTorn(maxAttempts: Int = 8, read: suspend () -> T): T {
    for (attempt in 0 until maxAttempts) {
        try {
            return read()
        } catch (e: Exception) {
            if (!isTornRead(e)) throw e
            delay(minOf(4_000L, 250L shl attempt))
        }
    }
    return read()
}

/**
 * Two ways Android puts it. The second is what newer versions say when the row asked for is no
 * longer there: "too big", while asking for a row past the last one ("requiredPos=5630,
 * totalRows=3617"). A row that really is too big is one of the rows there are, and stays an error.
 */
internal fun isTornRead(e: Throwable): Boolean {
    val said = e.message ?: return false
    if (e is IllegalStateException && "from CursorWindow" in said) return true
    if (e !is android.database.sqlite.SQLiteException) return false
    val (asked, rows) = GONE_ROW.find(said)?.destructured ?: return false
    return asked.toLong() >= rows.toLong()
}

private val GONE_ROW = Regex("CursorWindow requiredPos=(\\d+), totalRows=(\\d+)")
