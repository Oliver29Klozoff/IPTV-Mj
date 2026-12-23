package com.iptvapp.stability

import android.app.Activity
import android.content.Intent
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * Nothing in MKTV holds on to a screen that has been closed: on a TV, MKTV stays open for days, and
 * every screen still held keeps its pictures and lists in memory. Looks for closed screens from
 * MKTV's own statics and from what they lead to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-420dpi")
class ClosedScreensTest {
    @get:Rule val screens = ScreenRule()
    private var real: RealScreens? = null
    @After fun clean() { real?.close(); PhoneTour.become("phone") }

    /** The way from one of MKTV's statics to a closed screen, or null. */
    private fun heldBy(closed: Set<Activity>, roots: List<Pair<String, Any>>): String? {
        val seen = IdentityHashMap<Any, Unit>()
        val queue = ArrayDeque<Pair<Any, String>>()
        for ((n, r) in roots) if (seen.put(r, Unit) == null) queue += r to n
        while (queue.isNotEmpty()) {
            val (o, path) = queue.removeFirst()
            if (closed.any { it === o }) return path
            if (path.count { it == '>' } > 14) continue
            // Lets go once Android confirms the search has stopped, which nothing here does.
            if (o is android.net.nsd.NsdManager) continue
            fun add(v: Any?, name: String) {
                if (v == null || v is String || v is Number || v is Boolean || v is Class<*> || v is ClassLoader || v is java.lang.ref.Reference<*> || v is Thread) return
                if (seen.put(v, Unit) == null) queue += v to "$path > $name"
            }
            when {
                o.javaClass.isArray -> if (!o.javaClass.componentType!!.isPrimitive) (o as Array<*>).forEachIndexed { i, v -> add(v, "[$i]") }
                else -> {
                    var c: Class<*>? = o.javaClass
                    while (c != null && c != Any::class.java) {
                        for (f in c.declaredFields) {
                            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                            val v = try { f.isAccessible = true; f.get(o) } catch (_: Throwable) { continue }
                            add(v, "${o.javaClass.simpleName}.${f.name}")
                        }
                        c = c.superclass
                    }
                }
            }
        }
        return null
    }

    /** MKTV's own objects and statics. */
    private fun roots(): List<Pair<String, Any>> {
        val classes = javaClass.classLoader!!.let { l ->
            val dir = java.io.File(System.getProperty("user.dir"), "build/tmp/kotlin-classes/debug")
            dir.walkTopDown().filter { it.extension == "class" }.map { it.relativeTo(dir).path.removeSuffix(".class").replace(java.io.File.separatorChar, '.') }
                .filter { it.startsWith("com.iptvapp.") && "_Impl" !in it && "Hilt" !in it && "Dagger" !in it }.toList()
                .mapNotNull { n -> runCatching { Class.forName(n, false, l) }.getOrNull() }
        }
        return classes.flatMap { c ->
            c.declaredFields.filter { Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.mapNotNull { f ->
                runCatching { f.isAccessible = true; f.get(null) }.getOrNull()?.takeIf { it !is String && it !is Number && it !is Enum<*> }?.let { "${c.name.removePrefix("com.iptvapp.")}.${f.name}" to it }
            }
        }
    }

    private fun tour(mode: InterfaceMode) {
        val r = RealScreens(screens, mode, touch = true).also { real = it }
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(r.app)
        with(PhoneTour) { r.others() }
        @Suppress("UNCHECKED_CAST")
        val all = r.app.packageManager.getPackageInfo(r.app.packageName, android.content.pm.PackageManager.GET_ACTIVITIES).activities!!
            .map { it.name }.filter { it.startsWith("com.iptvapp.") }.distinct().map { Class.forName(it) as Class<out Activity> }
        val closed = java.util.Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
        // The code scanner needs a camera and Google's scanner, which a test has neither of.
        for (type in all.filter { it.simpleName != "CastQrScanActivity" }) {
            val intent = Intent(r.app, type)
            if (type.simpleName == "PlayerActivity") intent.putExtra("stream_url", r.provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102)
            val c = screens.track(Robolectric.buildActivity(type, intent))
            c.create()
            if (!c.get().isFinishing) { c.start().postCreate(null).resume().visible(); r.settle(8); c.pause().stop() }
            c.destroy()
            closed += c.get()
        }
        r.settle(40)
        // Anything that lets go by itself after a while has done so by now.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(120, java.util.concurrent.TimeUnit.SECONDS)
        r.settle(10)
        val from = roots() + ("application" to r.app)
        check(from.size > 50) { "only ${from.size} places to look from" }
        val found = LinkedHashMap<String, String>()
        for (a in closed) heldBy(setOf(a), from)?.let { found[a.javaClass.simpleName] = it }
        assertEquals("", found.entries.joinToString("\n") { "${it.key} is still held by ${it.value}" })
    }

    @Test fun classic() = tour(InterfaceMode.CLASSIC)
    @Test fun cinematic() = tour(InterfaceMode.CINEMATIC)
}
