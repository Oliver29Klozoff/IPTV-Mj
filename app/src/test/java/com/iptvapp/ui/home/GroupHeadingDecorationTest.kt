package com.iptvapp.ui.home

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.repository.GroupHeadings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** v8.74: a provider's heading makes room above its first group and is no row of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GroupHeadingDecorationTest {
    private val context: Context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_IptvApp)
    private val acme = GroupHeadings.From("1", "Acme")
    private val beta = GroupHeadings.From("2", "Beta")
    private val roost = GroupHeadings(mapOf((-1 to "live") to mapOf("1" to acme, "2" to acme, "3" to beta),
        (0 to "vod") to mapOf("7" to acme, "8" to beta)), mapOf(-1 to "Home", 0 to "Other"))

    private fun list(adapter: RecyclerView.Adapter<*>, orientation: Int = RecyclerView.VERTICAL) = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context, orientation, false)
        itemAnimator = null
        this.adapter = adapter
        GroupHeadingDecoration.attach(this, 0xFFFFFFFF.toInt())
    }
    private fun RecyclerView.lay() {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        layout(0, 0, 600, 1200)
        draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(600, 1200, android.graphics.Bitmap.Config.ARGB_8888)))
    }
    private fun live(vararg ids: String) = ids.map { CategoryEntity(it, "G$it", 0, "live") }
    private fun RecyclerView.room(i: Int) = layoutManager!!.getTopDecorationHeight(layoutManager!!.findViewByPosition(i)!!) > 0

    @Test fun roomAboveEachProvidersFirstGroup() {
        val adapter = CategoryAdapter({}); val rv = list(adapter)
        adapter.submitList(live("1", "2", "3")); rv.lay()
        assertEquals("nothing known", listOf(false, false, false), (0..2).map { rv.room(it) })
        adapter.submitHeadings(roost); rv.lay()
        assertEquals(listOf(true, false, true), (0..2).map { rv.room(it) })
        assertEquals("no rows added", 3, adapter.itemCount)
        // The first group goes: the next one, which stays as it is, takes the heading over.
        adapter.submitList(live("2", "3"))
        // The difference is worked out on another thread.
        val until = System.currentTimeMillis() + 10_000
        while (adapter.itemCount != 2 && System.currentTimeMillis() < until) { Thread.sleep(10); shadowOf(android.os.Looper.getMainLooper()).idle() }
        assertEquals(2, adapter.itemCount); rv.lay()
        assertEquals(listOf(true, true), (0..1).map { rv.room(it) })
        adapter.submitHeadings(GroupHeadings()); rv.lay()
        assertEquals(listOf(false, false), (0..1).map { rv.room(it) })
    }

    @Test fun chipsHaveItBeforeThem() {
        val adapter = LiveCategoryAdapter({}); val rv = list(adapter, RecyclerView.HORIZONTAL)
        adapter.submitHeadings(roost); adapter.submitList(live("1", "3").map(LiveCategoryRow::fromPrimary)); rv.lay()
        assertTrue(rv.layoutManager!!.getLeftDecorationWidth(rv.layoutManager!!.findViewByPosition(0)!!) > 0)
        assertEquals(false, rv.room(0))
    }

    @Test fun anExtraProvidersGroupsOnPhoneAndTv() {
        fun of(vararg ids: String) = ids.map { CategoryEntity(it, "G", 0, "merged_vod_category") }
        val phone = of("0:7", "0:8").map { it.asGroup(false, null) }
        val tv = of("7", "8").map { it.asGroup(false) { kind -> if (kind == "vod") 0 else null } }
        assertEquals(listOf("Acme", "Beta"), roost.above(phone))
        assertEquals(phone, tv)
        assertEquals("a server, not a group", null, CategoryEntity("0", "Other", 0, "merged_vod_server").asGroup(false, null))
    }
}
