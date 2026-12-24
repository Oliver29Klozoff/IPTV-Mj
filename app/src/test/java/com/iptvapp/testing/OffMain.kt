package com.iptvapp.testing

import kotlinx.coroutines.runBlocking
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.FutureTask

/**
 * Runs [block] on another thread while the main thread keeps working. Settings are saved one after
 * the other, and a screen's own last one may still be waiting for the main thread: a test that
 * blocks that thread to change a setting then waits forever.
 */
fun offMain(block: suspend () -> Unit) {
    val work = FutureTask { runBlocking { block() } }
    kotlin.concurrent.thread(isDaemon = true) { work.run() }
    val end = System.nanoTime() + 60_000_000_000L
    while (!work.isDone) {
        check(System.nanoTime() < end) { "Still not done after a minute" }
        ShadowLooper.idleMainLooper()
        Thread.sleep(1)
    }
    work.get()
}
