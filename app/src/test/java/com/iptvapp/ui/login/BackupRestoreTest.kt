package com.iptvapp.ui.login

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Restore from an MKTV backup file" on the login screen: the only way a backup is restored there. */
@RunWith(RobolectricTestRunner::class)
class BackupRestoreTest {

    @Test
    fun aBackupsSavedLoginIsRead() {
        val json = JSONObject("""{"serverUrl":"http://p.tv:8080","username":"jan","password":"p@ss","favoriteChannelIds":[1,2]}""")
        assertEquals(BackupRestore.SavedLogin("http://p.tv:8080", "jan", "p@ss"), BackupRestore.savedLogin(json))
    }

    @Test
    fun backupsWithoutALoginAreRefused() {
        assertNull(BackupRestore.savedLogin(JSONObject("""{"favoriteChannelIds":[1]}""")))
        assertNull(BackupRestore.savedLogin(JSONObject("""{"serverUrl":"http://p.tv"}""")))
        assertNull(BackupRestore.savedLogin(JSONObject("""{"username":"jan"}""")))
    }

    @Test
    fun theSavedLoginNeverPrintsItself() {
        val text = BackupRestore.SavedLogin("http://p.tv", "jan", "topsecret").toString()
        assertFalse(text.contains("topsecret") || text.contains("jan") || text.contains("p.tv"))
    }
}
