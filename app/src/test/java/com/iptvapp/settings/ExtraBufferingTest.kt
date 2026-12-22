package com.iptvapp.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.local.ExtraBuffering
import com.iptvapp.data.local.ExtraBuffering.AUTO
import com.iptvapp.data.local.ExtraBuffering.OFF
import com.iptvapp.data.local.ExtraBuffering.ON
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Extra buffering as Auto / On / Off: migration, stalls, restarts and backups (v8.59). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ExtraBufferingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val legacyKey = booleanPreferencesKey("extra_buffering_enabled")
    private val modeKey = stringPreferencesKey("extra_buffering_mode")

    @Before @After fun clean() = runBlocking {
        context.dataStore.edit { it.clear() }
        ExtraBuffering.sessionBoost = false
    }

    @Test fun upgradesKeepWhatPeopleHad() {
        assertEquals("no saved value: the old default", ON, ExtraBuffering.resolve(null, null))
        assertEquals(ON, ExtraBuffering.resolve(null, true))
        assertEquals(OFF, ExtraBuffering.resolve(null, false))
        assertEquals("the new key wins", AUTO, ExtraBuffering.resolve(AUTO, false))
        assertEquals("an unknown value falls back to the boolean", OFF, ExtraBuffering.resolve("bogus", false))
    }

    @Test fun absentKeysReadAsOnAndOldBooleansAsOnOrOff() = runBlocking {
        val prefs = PreferencesManager(context)
        assertEquals(ON, prefs.extraBufferingMode.first())
        assertTrue(prefs.extraBufferingEnabled.first())
        context.dataStore.edit { it[legacyKey] = false }
        assertEquals(OFF, prefs.extraBufferingMode.first())
        assertFalse(prefs.extraBufferingEnabled.first())
    }

    @Test fun choosingAModeKeepsTheOldBooleanInStep() = runBlocking {
        val prefs = PreferencesManager(context)
        prefs.setExtraBufferingMode(AUTO)
        var p = context.dataStore.data.first()
        assertEquals(AUTO, p[modeKey])
        assertEquals("older MKTV reads Auto as its default, on", true, p[legacyKey])
        prefs.setExtraBufferingMode(OFF)
        p = context.dataStore.data.first()
        assertEquals(OFF, p[modeKey])
        assertEquals(false, p[legacyKey])
        prefs.setExtraBufferingEnabled(true) // a pre-v8.59 caller
        assertEquals(ON, prefs.extraBufferingMode.first())
    }

    @Test fun explicitOffSurvivesRepeatedStallsAndARestart() = runBlocking {
        PreferencesManager(context).setExtraBufferingMode(OFF)
        val stalls = mutableListOf<Long>()
        var now = 0L
        repeat(20) { now += 5_000; assertFalse(ExtraBuffering.shouldBoost(OFF, stalls, now)) }
        assertFalse(ExtraBuffering.sessionBoost)
        val afterRestart = PreferencesManager(context)
        assertEquals(OFF, afterRestart.extraBufferingMode.first())
        assertFalse(afterRestart.extraBufferingEnabled.first())
    }

    @Test fun explicitOnNeverNeedsABoostAndStaysOn() {
        val stalls = mutableListOf<Long>()
        repeat(10) { assertFalse(ExtraBuffering.shouldBoost(ON, stalls, it * 1_000L)) }
        assertTrue(ExtraBuffering.effective(ON, boost = false))
    }

    @Test fun autoBoostsForTheSessionOnlyAndNeverRewritesTheChoice() = runBlocking {
        val prefs = PreferencesManager(context)
        prefs.setExtraBufferingMode(AUTO)
        assertFalse(prefs.extraBufferingEnabled.first())
        val stalls = mutableListOf<Long>()
        assertFalse(ExtraBuffering.shouldBoost(AUTO, stalls, 0))
        assertFalse(ExtraBuffering.shouldBoost(AUTO, stalls, 200_000)) // the first aged out
        assertFalse(ExtraBuffering.shouldBoost(AUTO, stalls, 210_000))
        assertTrue(ExtraBuffering.shouldBoost(AUTO, stalls, 220_000))
        ExtraBuffering.sessionBoost = true
        assertTrue(prefs.extraBufferingEnabled.first())
        assertFalse("once per session", ExtraBuffering.shouldBoost(AUTO, stalls, 230_000))
        assertEquals("the saved choice is still Auto", AUTO, prefs.extraBufferingMode.first())
        assertEquals(AUTO, context.dataStore.data.first()[modeKey])
        // A new session (process) starts without the boost.
        ExtraBuffering.sessionBoost = false
        assertFalse(prefs.extraBufferingEnabled.first())
    }

    @Test fun backupsRoundTripAndOlderBackupsStillRestore() {
        for (mode in listOf(AUTO, ON, OFF)) {
            // What a v8.59 backup writes, read back.
            assertEquals(mode, ExtraBuffering.fromBackup(mode, ExtraBuffering.legacyFor(mode)))
            // The same backup read by the old reader (boolean only) gives a sensible value.
            assertEquals(mode != OFF, ExtraBuffering.legacyFor(mode))
        }
        assertEquals("pre-v8.59 backup, on", ON, ExtraBuffering.fromBackup(null, true))
        assertEquals("pre-v8.59 backup, off", OFF, ExtraBuffering.fromBackup(null, false))
        assertNull("not in the file: leave the setting alone", ExtraBuffering.fromBackup(null, null))
        assertEquals("a damaged mode uses the boolean", OFF, ExtraBuffering.fromBackup("x", false))
    }
}
