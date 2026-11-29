package com.iptvapp.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpgImportServerTest {

    @Test
    fun aFormPostIsDecoded() {
        assertEquals("https://provider.com/xmltv.php",
            EpgImportServer.extractUrl("url=https%3A%2F%2Fprovider.com%2Fxmltv.php"))
        assertEquals("http://p.tv:8080/xmltv.php?username=1&password=2",
            EpgImportServer.extractUrl("url=http%3A%2F%2Fp.tv%3A8080%2Fxmltv.php%3Fusername%3D1%26password%3D2"))
    }

    @Test
    fun aPlainPasteIsTrimmed() {
        assertEquals("https://epg.example.com/guide.xml.gz", EpgImportServer.extractUrl("  \"https://epg.example.com/guide.xml.gz\"\n"))
        assertEquals("a link wrapped across lines joins back up",
            "http://epg.example.com/a.xml", EpgImportServer.extractUrl("http://epg.example.com/\na.xml"))
    }

    @Test
    fun onlyWebLinksAreAccepted() {
        assertNull(EpgImportServer.extractUrl(""))
        assertNull(EpgImportServer.extractUrl("url="))
        assertNull(EpgImportServer.extractUrl("provider.tv/xmltv.php"))
        assertNull(EpgImportServer.extractUrl("file:///sdcard/guide.xml"))
        assertNull(EpgImportServer.extractUrl("javascript:alert(1)"))
        assertNull(EpgImportServer.extractUrl("http://"))
    }
}
