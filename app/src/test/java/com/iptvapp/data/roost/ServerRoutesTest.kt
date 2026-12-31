package com.iptvapp.data.roost

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServerRoutesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost()
    private val away = FakeRoost(front = null, full = false)
    private val client = OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor).build()

    @After fun close() {
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest()
        home.stop(); away.stop()
    }

    /** As the player does it: never on the main thread, which doesn't wait for an answer. */
    private fun <T> offMain(block: () -> T): T = java.util.concurrent.CompletableFuture.supplyAsync(block).get(30, java.util.concurrent.TimeUnit.SECONDS)

    private fun get(url: String) = offMain { client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() } }
    private fun FakeRoost.plays() = asked.count { it.startsWith("/live/") }

    @Test fun homeWhileRoostAnswersThereAndAwayOtherwise() {
        ServerRoutes.save(context, home.address + "/", away.address, full = false)
        get("${home.address}/live/u/p/1.ts")
        assertEquals(1 to 0, home.plays() to away.plays())

        // Another network: something else has that address there.
        home.front = "Printer setup"
        ServerRoutes.networkChanged()
        get("${home.address}/live/u/p/1.ts?a=b%20c")
        assertEquals("/live/u/p/1.ts?a=b%20c", away.asked.last())
        assertEquals("the login never went to the stranger", 1, home.plays())

        home.front = FakeRoost.FRONT
        ServerRoutes.networkChanged()
        get("${home.address}/live/u/p/1.ts")
        assertEquals(2 to 1, home.plays() to away.plays())
    }

    @Test fun aRequestThatCantReachHomeIsSentAwayOnce() {
        var now = 0L
        ServerRoutes.clock = { now }
        try {
            ServerRoutes.save(context, home.address, away.address, full = false)
            get("${home.address}/live/u/p/1.ts")
            home.stop()
            now += 10_000
            get("${home.address}/live/u/p/2.ts")
            assertEquals(listOf("/live/u/p/2.ts"), away.asked.toList())
        } finally {
            ServerRoutes.clock = { System.nanoTime() / 1_000_000 }
        }
    }

    @Test fun onlyThatServerIsTouched() {
        ServerRoutes.isRoost = { false }
        ServerRoutes.save(context, "http://10.0.0.2:8180", "https://out.example/base", full = false)
        fun r(u: String) = offMain { ServerRoutes.resolve(u) }
        assertEquals("https://out.example/base/live/u/p/1.ts", r("http://10.0.0.2:8180/live/u/p/1.ts"))
        assertEquals("https://out.example/base", r("http://10.0.0.2:8180"))
        for (u in listOf("http://10.0.0.2:8181/live/1.ts", "http://10.0.0.20:8180/live/1.ts", "https://10.0.0.2:8180/a", "http://other.example/?x=http://10.0.0.2:8180/", "content://media/1"))
            assertEquals(u, r(u))
        assertTrue(offMain { ServerRoutes.listsAreShort("http://10.0.0.2:8180") })
        assertFalse(offMain { ServerRoutes.listsAreShort("http://other.example") })
        ServerRoutes.save(context, "http://10.0.0.2:8180", "http://100.64.0.1:8180", full = true)
        assertFalse("a VPN home has the whole list", offMain { ServerRoutes.listsAreShort("http://10.0.0.2:8180") })
    }

    @Test fun savedForTheNextStartAndMovedWithTheProvider() {
        ServerRoutes.save(context, "http://10.0.0.2:8180", "https://out.example", full = false)
        ServerRoutes.moved("http://10.0.0.2:8180/", "http://10.0.0.3:8180", stillUsed = false)
        ServerRoutes.resetForTest()
        ServerRoutes.install(context)
        assertEquals(listOf(ServerRoutes.Route("http://10.0.0.3:8180", "https://out.example", false)), ServerRoutes.all())
        ServerRoutes.save(context, "http://10.0.0.3:8180", "", full = false)
        assertNull(ServerRoutes.routeFor("http://10.0.0.3:8180"))
    }

    @Test fun whatIsTriedForATypedAddress() {
        fun home(s: String) = RoostConnector.candidates(s, atHome = true)
        fun away(s: String) = RoostConnector.candidates(s, atHome = false)
        assertEquals(listOf("http://192.168.1.20:8180"), home("192.168.1.20"))
        assertEquals(listOf("http://192.168.1.20:9000"), home(" 192.168.1.20:9000/ "))
        assertEquals(listOf("https://roost.me.workers.dev"), away("roost.me.workers.dev"))
        assertEquals(listOf("http://100.101.1.2:8180"), away("100.101.1.2"))
        assertEquals(listOf("http://pc.tail1.ts.net:8180"), away("pc.tail1.ts.net"))
        assertEquals(listOf("http://my.example:81"), away("http://my.example:81"))
    }
}
