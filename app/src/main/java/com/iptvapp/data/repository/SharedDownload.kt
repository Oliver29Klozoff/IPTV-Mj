package com.iptvapp.data.repository

import kotlinx.coroutines.CompletableDeferred

/**
 * One guide download for everyone asking for the same guide at the same time.
 *
 * The automatic refresh, one started by hand and Home's own top-up can overlap. Each used to
 * download and read the provider's whole guide, tens of megabytes held in memory twice or more on
 * a small TV stick, and only the last one could be saved anyway.
 */
internal class SharedDownload<K : Any> {
    private class Run(val number: Long) { val wrote = CompletableDeferred<Int>() }

    private val running = HashMap<K, Run>()
    private var started = 0L

    /**
     * [download]'s answer, or that of the one already going for [key]. One that was under way
     * before this was asked and brought nothing (it failed, was stopped, or a correction was saved
     * meanwhile) isn't an answer to this: then it is tried once more, again once for everyone.
     */
    suspend fun of(key: K, download: suspend () -> Int): Int {
        val asked = synchronized(running) { started }
        while (true) {
            val mine: Run?
            val going: Run
            synchronized(running) {
                val there = running[key]
                mine = if (there == null) Run(++started).also { running[key] = it } else null
                going = there ?: mine!!
            }
            if (mine == null) {
                val wrote = going.wrote.await()
                if (wrote > 0 || going.number > asked) return wrote
                continue
            }
            var wrote = 0
            try {
                wrote = download()
                return wrote
            } finally {
                synchronized(running) { running.remove(key) }
                mine.wrote.complete(wrote)
            }
        }
    }
}
