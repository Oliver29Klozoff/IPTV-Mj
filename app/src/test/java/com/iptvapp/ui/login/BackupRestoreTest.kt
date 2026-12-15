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
    fun aPendingBackupOnlyGoesToItsOwnAccount() {
        val pending = BackupRestore.Pending(android.net.Uri.parse("content://x/backup.json"), "http://p.tv:8080", "jan")
        assert(pending.isFor("p.tv:8080", "jan"))
        assert(pending.isFor("HTTPS://P.tv:8080/", " jan "))
        assertFalse(pending.isFor("other.tv:8080", "jan"))
        assertFalse(pending.isFor("p.tv:8080", "eve"))
        assertFalse(pending.isFor("p.tv:9090", "jan"))
        assertFalse(pending.isFor("", "jan"))
    }

    @Test
    fun theSavedLoginNeverPrintsItself() {
        val text = BackupRestore.SavedLogin("http://p.tv", "jan", "topsecret").toString()
        assertFalse(text.contains("topsecret") || text.contains("jan") || text.contains("p.tv"))
    }
}
