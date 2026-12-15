package com.iptvapp.util

import com.iptvapp.util.ServerAddress.Invalid
import com.iptvapp.util.ServerAddress.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {

    private fun ok(input: String) = ServerAddress.normalize(input) as Result.Ok
    private fun error(input: String) = (ServerAddress.normalize(input) as Result.Error).reason

    @Test
    fun noSchemeNoPortTriesHttpsThenHttp() {
        val r = ok("provider.tv")
        assertEquals(listOf("https://provider.tv", "http://provider.tv"), r.candidates)
        assertFalse(r.schemeTyped)
    }

    @Test
    fun noSchemeWithPortIsHttpExceptFor443() {
        assertEquals(listOf("http://provider.tv:8080"), ok("provider.tv:8080").candidates)
        assertEquals(listOf("http://provider.tv:80"), ok("provider.tv:80").candidates)
        assertEquals(listOf("https://provider.tv:443"), ok("provider.tv:443").candidates)
    }

    @Test
    fun typedSchemeIsUsedExactlyAndNothingElseIsTried() {
        val http = ok("http://provider.tv:8080")
        assertEquals(listOf("http://provider.tv:8080"), http.candidates)
        assertTrue(http.schemeTyped)
        assertEquals(listOf("https://provider.tv"), ok("HTTPS://provider.tv").candidates)
    }

    @Test
    fun portAndBasePathAreKept() {
        assertEquals("http://provider.tv:25461/iptv/live", ok("http://provider.tv:25461/iptv/live/").primary)
        assertEquals(listOf("http://10.0.0.5:8000/panel"), ok("10.0.0.5:8000/panel").candidates)
    }

    @Test
    fun pastedApiFileQueryAndTrailingSlashesGo() {
        assertEquals("http://p.tv:8080", ok("http://p.tv:8080/get.php?username=a&password=b&type=m3u_plus").primary)
        assertEquals("http://p.tv:8080/base", ok("http://p.tv:8080/base/player_api.php").primary)
        assertEquals("http://p.tv", ok("http://p.tv///").primary)
        assertEquals("http://p.tv:8080", ok("http://p.tv:8080/xmltv.php").primary)
    }

    @Test
    fun pastedWrappingIsDropped() {
        assertEquals("http://p.tv:8080", ok("  \"http://p.tv:8080\"\n").primary)
        assertEquals("http://p.tv:8080", ok("<http://p.tv:8080>").primary)
        assertEquals("http://p.tv:8080", ok("http://p.tv: 8080").primary)
    }

    @Test
    fun badAddressesAreRefusedWithAReason() {
        assertEquals(Invalid.EMPTY, error("   "))
        assertEquals(Invalid.UNSUPPORTED_SCHEME, error("ftp://p.tv"))
        assertEquals(Invalid.UNSUPPORTED_SCHEME, error("rtmp://p.tv/live"))
        assertEquals(Invalid.UNSUPPORTED_SCHEME, error("javascript:alert(1)"))
        assertEquals(Invalid.NO_HOST, error("http://"))
        assertEquals(Invalid.NO_HOST, error("http:///path"))
        assertEquals(Invalid.NO_HOST, error("user:pass@p.tv"))
        assertEquals(Invalid.BAD_PORT, error("p.tv:99999"))
        assertEquals(Invalid.BAD_PORT, error("p.tv:80a"))
        assertEquals(Invalid.BAD_PORT, error("p.tv:"))
    }

    @Test
    fun everyReasonHasAPlainMessage() {
        for (r in Invalid.values()) assertTrue(ServerAddress.message(r).isNotBlank())
    }

    @Test
    fun sameServerKeyIgnoresSchemeAndHostCase() {
        assertEquals(ServerAddress.sameServerKey("http://P.tv:8080/"), ServerAddress.sameServerKey("p.tv:8080"))
    }
}
