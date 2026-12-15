package com.iptvapp.data.moviechannels

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** My Channels arriving from another device: added, updated or merged without losing anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomChannelSyncTest {
    private fun ch(name: String, rev: Int = 1, picks: List<String> = listOf("v1")) =
        CustomChannel(CustomChannel.newId(), name, picks = picks, revision = rev, createdDay = 100)

    @Test
    fun aNewChannelIsAddedAtTheEndWithoutTouchingOthers() {
        val a = ch("A"); val b = ch("B")
        val out = CustomChannelStore.upsertFromSync(listOf(a), b)
        assertEquals(listOf(a, b), out)
    }

    @Test
    fun theSameChannelWithNewContentReplacesItAndBumpsTheRevision() {
        val a = ch("A", rev = 3)
        val changed = a.copy(name = "A2", picks = listOf("v1", "v2"), revision = 2, createdDay = 200)
        val out = CustomChannelStore.upsertFromSync(listOf(a), changed)
        assertEquals(1, out.size)
        assertEquals("A2", out[0].name)
        assertEquals(4, out[0].revision) // above both, so its schedules are built again
        assertEquals(200, out[0].createdDay) // new content starts on the day it was set
    }

    @Test
    fun aRenameKeepsTheChannelsStartDay() {
        val a = ch("A")
        val out = CustomChannelStore.upsertFromSync(listOf(a), a.copy(name = "Renamed", createdDay = 999))
        assertEquals(100, out[0].createdDay)
    }

    @Test
    fun anUnchangedCopyChangesNothing() {
        val a = ch("A", rev = 5)
        val list = listOf(a)
        assertSame(list, CustomChannelStore.upsertFromSync(list, a.copy(revision = 2)))
    }

    @Test
    fun aWholeListSyncKeepsBothSidesAndTheNewerRevision() {
        val shared = ch("Shared", rev = 4)
        val onlyHere = ch("Here")
        val onlyThere = ch("There")
        val olderTheirs = shared.copy(name = "Old name", revision = 2)
        val out = CustomChannelStore.mergeSyncLists(listOf(shared, onlyHere), listOf(olderTheirs, onlyThere))
        assertEquals(listOf(shared.id, onlyHere.id, onlyThere.id), out.map { it.id })
        assertEquals("Shared", out[0].name) // ours was newer

        val newerTheirs = shared.copy(name = "New name", revision = 4) // a tie: theirs
        assertEquals("New name", CustomChannelStore.mergeSyncLists(listOf(shared), listOf(newerTheirs))[0].name)
    }

    @Test
    fun aFullListTakesNoMore() {
        val full = (1..CustomChannel.MAX_CHANNELS).map { ch("C$it") }
        val out = CustomChannelStore.mergeSyncLists(full, listOf(ch("One too many")))
        assertEquals(CustomChannel.MAX_CHANNELS, out.size)
        assertFalse(out.any { it.name == "One too many" })
    }

    @Test
    fun jsonRoundTripKeepsEveryRuleAndNothingElse() {
        val c = CustomChannel(
            CustomChannel.newId(), "Bond", picks = listOf("v7", "s9"), categoryIds = listOf("12"), favorites = true,
            titleMatch = "James Bond", order = CustomChannel.Order.IN_ORDER, color = CustomChannel.COLORS[3],
            icon = CustomChannel.ICONS[2], enabled = false, revision = 6, createdDay = 300, usePrefs = true,
        )
        val o = c.toJson()
        assertEquals(c, CustomChannel.fromJson(o))
        assertEquals(
            setOf("id", "name", "picks", "categories", "favorites", "match", "order", "color", "icon", "enabled", "revision", "createdDay", "usePrefs"),
            o.keys().asSequence().toSet(),
        )
    }
}
