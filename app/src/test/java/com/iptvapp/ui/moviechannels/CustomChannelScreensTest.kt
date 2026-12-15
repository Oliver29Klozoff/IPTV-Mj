package com.iptvapp.ui.moviechannels

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.databinding.ActivityCustomChannelEditorBinding
import com.iptvapp.databinding.ActivityCustomChannelsBinding
import com.iptvapp.databinding.ItemCustomChannelBinding
import com.iptvapp.databinding.ItemCustomPickBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * My Channels' screens for a remote and a touchscreen: every control can take focus and shows it,
 * buttons say what they do, nothing needs a drag, and the editor's first step is the only one showing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomChannelScreensTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_IptvApp)
    }

    private fun descendants(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()

    @Test
    fun theEditorStartsOnStepOneWithBackAndNextReachable() {
        val b = ActivityCustomChannelEditorBinding.inflate(LayoutInflater.from(context))
        assertEquals(View.VISIBLE, b.panelCceName.visibility)
        listOf(b.panelCceContent, b.panelCceOrder, b.panelCcePreview).forEach { assertEquals(View.GONE, it.visibility) }
        listOf(b.btnCceBack, b.btnCceNext, b.btnCceClose, b.etCceName, b.btnCceShuffle, b.btnCceInOrder, b.btnCceFavorites).forEach {
            assertTrue(context.resources.getResourceEntryName(it.id), it.isFocusable)
        }
        assertTrue(b.btnCceClose.contentDescription.isNotBlank())
    }

    @Test
    fun eachChannelRowHasRemoteFriendlyButtonsInsteadOfDragging() {
        val b = ItemCustomChannelBinding.inflate(LayoutInflater.from(context))
        val buttons = listOf(b.btnCcEdit, b.btnCcUp, b.btnCcDown, b.btnCcToggle, b.btnCcDelete)
        buttons.forEach {
            assertTrue(it.isFocusable)
            assertTrue(it.isClickable)
            // The Rack focus ring (a ripple over a focused-state selector).
            assertTrue(it.background != null)
            assertTrue(it.layoutParams.height >= (48 * context.resources.displayMetrics.density).toInt())
        }
        // The row itself doesn't take focus: Left/Right walk its buttons.
        assertTrue(!b.root.isFocusable)
    }

    @Test
    fun theManageScreenHasCreateUpTop() {
        val b = ActivityCustomChannelsBinding.inflate(LayoutInflater.from(context))
        assertTrue(b.btnCcCreate.isFocusable)
        assertTrue(b.btnCcCreate.contentDescription.isNotBlank())
        assertTrue(b.btnCcBack.isFocusable)
    }

    @Test
    fun pickRowsAreLargeEnoughToTouch() {
        val b = ItemCustomPickBinding.inflate(LayoutInflater.from(context))
        val dp = context.resources.displayMetrics.density
        assertTrue(b.cpRow.minimumHeight >= (48 * dp).toInt())
        // Order buttons are hidden until the order step.
        listOf(b.btnCpUp, b.btnCpDown, b.btnCpRemove).forEach { assertEquals(View.GONE, it.visibility) }
        assertTrue(descendants(b.root).none { it is android.widget.EditText })
    }

    @Test
    fun aDraftSurvivesTurningTheScreenEvenWithoutAName() {
        val draft = CustomChannel(id = CustomChannel.newId(), name = "", picks = listOf("v1", "s7"), favorites = true, revision = 2, createdDay = 5)
        val back = CustomChannelEditorActivity.draftFromJson(CustomChannelEditorActivity.draftToJson(draft))
        assertEquals(draft, back)
        val named = draft.copy(name = "Movie Night")
        assertEquals(named, CustomChannelEditorActivity.draftFromJson(CustomChannelEditorActivity.draftToJson(named)))
    }
}
