package com.iptvapp.ui.concierge

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.data.concierge.ConciergeParser
import com.iptvapp.data.moviechannels.SmartRules
import com.iptvapp.databinding.ActivitySearchBinding
import com.iptvapp.ui.moviechannels.SmartChannelEditorActivity
import com.iptvapp.ui.search.VoiceSearch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ways into the Concierge, the hand-over to the Smart Channel builder, and a device without voice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConciergeEntryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun searchHasAnAskButtonAfterTheMic() {
        context.setTheme(R.style.Theme_IptvApp)
        val b = ActivitySearchBinding.inflate(LayoutInflater.from(context))
        val bar = b.searchTopBar
        assertEquals(bar.indexOfChild(b.btnVoiceSearch) + 1, bar.indexOfChild(b.btnSearchConcierge))
        assertTrue(b.btnSearchConcierge.isFocusable)
        assertEquals(R.id.btnSearchConcierge, b.btnVoiceSearch.nextFocusRightId)
        assertEquals(R.id.btnVoiceSearch, b.btnSearchConcierge.nextFocusLeftId)
    }

    @Test
    fun noSpeechServiceMeansTyping() {
        // Robolectric has no recognizer: the Concierge hides its mic and says to type.
        assertFalse(VoiceSearch.isAvailable(context))
    }

    @Test
    fun theBuilderGetsExactlyTheRulesTheRequestMade() {
        val q = ConciergeParser.parse("make a channel of 80s and 90s action movies rated 7 or higher, no horror", null, 2026).query
        val rules = q.movieRules()
        val intent = SmartChannelEditorActivity.createIntent(context).putExtra(SmartChannelEditorActivity.EXTRA_RULES, rules.toJson().toString())
        val back = SmartRules.fromJson(JSONObject(intent.getStringExtra(SmartChannelEditorActivity.EXTRA_RULES)!!))!!
        assertEquals(rules.matchSignature, back.matchSignature)
        assertEquals(listOf("action"), back.genres)
        assertEquals(listOf(1980, 1990), back.decades)
        assertEquals(listOf("horror"), back.excludeGenres)
        assertEquals(7.0, back.minRating!!, 0.0)
        // A new channel: no id, so the builder starts it fresh and only CREATE saves it.
        assertFalse(intent.hasExtra(SmartChannelEditorActivity.EXTRA_ID))
    }

    @Test
    fun conciergeOpensWithARequest() {
        val i = ConciergeActivity.intent(context).putExtra(ConciergeActivity.EXTRA_ASK, "funny movies")
        assertEquals(ConciergeActivity::class.java.name, i.component!!.className)
        assertEquals("funny movies", i.getStringExtra(ConciergeActivity.EXTRA_ASK))
    }
}
