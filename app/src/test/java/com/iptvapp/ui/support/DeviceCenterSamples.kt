package com.iptvapp.ui.support

import android.content.Context
import com.iptvapp.support.DeviceHealth
import com.iptvapp.support.DeviceHealthTest
import com.iptvapp.support.TrustedHelp
import com.iptvapp.BuildConfig
import org.json.JSONObject

/** Made-up trusted devices for Device Center tests and screenshots (no real people or devices). */
object DeviceCenterSamples {
    private const val H = 3_600_000L
    // Relative to the build so "Update available" stays inside the supported-release window after version bumps.
    private val V get() = BuildConfig.VERSION_CODE

    data class Seeded(val healthy: TrustedHelp.Pair, val broken: TrustedHelp.Pair, val legacy: TrustedHelp.Pair, val asleep: TrustedHelp.Pair, val low: TrustedHelp.Pair)

    fun seed(c: Context, now: Long = System.currentTimeMillis()): Seeded {
        fun p(label: String, type: String, model: String, group: String, vc: Int, fav: Boolean = false) =
            TrustedHelp.Pair(TrustedHelp.newSecret(), label, true, now - 30 * 24 * H, model = model, deviceType = type, versionCode = vc, group = group, favorite = fav)
        val healthy = p("Living room TV", "TV", "NVIDIA SHIELD Android TV", "My House", V, fav = true)
        val broken = p("Dad's Fire Stick", "TV", "Amazon AFTKA", "Dad's House", V - 3)
        val legacy = p("Guest room box", "TV", "Onn 4K Pro", "Family", V - 1)
        val asleep = p("Cabin TV", "TV", "Chromecast with Google TV", "Family", V)
        val low = p("Kitchen tablet", "Tablet", "Samsung SM-T220", "My House", V)
        c.getSharedPreferences("support_trusted", Context.MODE_PRIVATE).edit()
            .putString("pairs", TrustedHelp.toJson(listOf(healthy, broken, legacy, asleep, low))).putBoolean("listen", false).commit()
        val e = c.getSharedPreferences("device_center", Context.MODE_PRIVATE).edit()
        fun put(pair: TrustedHelp.Pair, s: DeviceHealth.Summary) {
            e.putString("h_${pair.inbox}", JSONObject().put("j", s.toJson()).put("at", s.sentAtMs).toString()).putLong("ha_${pair.inbox}", s.sentAtMs)
        }
        put(healthy, DeviceHealthTest.summary(now - 2 * H, vc = V))
        val bAt = now - 5 * H
        put(broken, DeviceHealthTest.summary(bAt, vc = V - 3, r = DeviceHealthTest.report(bAt, stalls = 27, guideUntil = bAt - 6 * H)))
        val sAt = now - 5 * 24 * H
        put(asleep, DeviceHealthTest.summary(sAt, vc = V))
        val lAt = now - 12 * 60_000L
        put(low, DeviceHealthTest.summary(lAt, vc = V, r = DeviceHealthTest.report(lAt, storage = "1.1 GB")).copy(deviceType = "Tablet", model = "Samsung SM-T220"))
        e.putLong("pend_${broken.inbox}", now - 3 * 60_000L)
            .putInt("latestCode", V).putString("latestName", BuildConfig.VERSION_NAME).putLong("latestAt", now)
            .putLong("lastPoll", now - 60_000L)
            .commit()
        return Seeded(healthy, broken, legacy, asleep, low)
    }
}
