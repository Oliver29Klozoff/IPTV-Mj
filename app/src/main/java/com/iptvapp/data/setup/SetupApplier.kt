package com.iptvapp.data.setup

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A restore point: what one import changed, cell by cell, with the value before ([Change.before]),
 * the value it meant to write ([Change.wanted]) and the value it really left ([Change.after], once
 * known). Undo puts back only cells still as the import left them; anything changed since needs its
 * own confirmation. Kept on this device only; never sent anywhere.
 */
data class RestorePoint(
    val id: String,
    val createdAtMs: Long,
    val label: String,
    val source: String,
    val packageId: String,
    val sections: Set<SetupSection>,
    val status: Status,
    val changes: List<Change>,
    val failed: Set<String> = emptySet(),
    /** The device's provider logins when it was made ([SetupCells.providerFingerprint]). */
    val providers: String = "",
) {
    enum class Status(val id: String) {
        /** Written before anything changed; still here after a crash means the import was cut short. */
        APPLYING("applying"),
        DONE("done"),
        PARTIAL("partial"),
        UNDONE("undone"),
        PARTLY_UNDONE("partly-undone");

        companion object {
            fun of(id: String?) = entries.firstOrNull { it.id == id }
        }
    }

    class Change(val cell: String, val before: Any?, val wanted: Any?, val after: Any? = null, val afterKnown: Boolean = false) {
        /** What the import left (or meant to, when that was never confirmed). */
        val result: Any? get() = if (afterKnown) after else wanted
    }

    val canUndo: Boolean get() = status == Status.DONE || status == Status.PARTIAL || status == Status.PARTLY_UNDONE

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("at", createdAtMs).put("label", label).put("source", source).put("pkg", packageId)
        .put("sections", JSONArray(sections.map { it.id })).put("status", status.id)
        .put("failed", JSONArray(failed.toList()))
        .put("prov", providers)
        .put("cells", JSONArray(changes.map { c ->
            JSONObject().put("c", c.cell).put("b", Cells.toJson(c.before)).put("w", Cells.toJson(c.wanted))
                .apply { if (c.afterKnown) put("a", Cells.toJson(c.after)) }
        }))

    companion object {
        fun fromJson(o: JSONObject): RestorePoint? {
            val id = o.optString("id").takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return null
            val cells = o.optJSONArray("cells") ?: return null
            return RestorePoint(
                id = id,
                createdAtMs = o.optLong("at"),
                label = o.optString("label"),
                source = o.optString("source"),
                packageId = o.optString("pkg"),
                sections = o.optJSONArray("sections")?.let { a -> (0 until a.length()).mapNotNull { SetupSection.of(a.optString(it)) }.toSet() }.orEmpty(),
                status = Status.of(o.optString("status")) ?: return null,
                changes = (0 until cells.length()).mapNotNull { i ->
                    val c = cells.optJSONObject(i) ?: return@mapNotNull null
                    Change(
                        c.optString("c").ifEmpty { return@mapNotNull null },
                        Cells.fromJson(c.opt("b")), Cells.fromJson(c.opt("w")),
                        Cells.fromJson(c.opt("a")), c.has("a"),
                    )
                },
                failed = o.optJSONArray("failed")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty(),
                providers = o.optString("prov"),
            )
        }
    }
}

/** Restore points on this device (files/setup/restore), newest first, with bounded retention. */
class RestoreStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val KEEP = 10
        const val MAX_AGE_MS = 90L * 24 * 3_600_000
    }

    private fun file(id: String) = File(dir, "$id.json")

    @Synchronized
    fun save(p: RestorePoint) {
        dir.mkdirs()
        SetupFiles.writeAtomically(file(p.id), p.toJson().toString())
    }

    @Synchronized
    fun get(id: String): RestorePoint? = file(id).takeIf { it.exists() }?.let { f ->
        runCatching { RestorePoint.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    @Synchronized
    fun all(): List<RestorePoint> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { f -> runCatching { RestorePoint.fromJson(JSONObject(f.readText())) }.getOrNull() }
        .sortedByDescending { it.createdAtMs }

    @Synchronized
    fun delete(id: String): Boolean = file(id).delete()

    /** An import cut short (the app stopped while it was being applied), if any. */
    fun interrupted(): RestorePoint? = all().firstOrNull { it.status == RestorePoint.Status.APPLYING }

    /** Whether the setup [packageId] was brought in before (and when). */
    fun appliedBefore(packageId: String): RestorePoint? =
        all().firstOrNull { it.packageId == packageId && (it.status == RestorePoint.Status.DONE || it.status == RestorePoint.Status.PARTIAL) }

    /** Keeps the newest [KEEP] and none older than [MAX_AGE_MS]; an import cut short always stays. */
    @Synchronized
    fun prune() {
        val now = clock()
        all().filter { it.status != RestorePoint.Status.APPLYING }.forEachIndexed { i, p ->
            if (i >= KEEP || now - p.createdAtMs > MAX_AGE_MS) delete(p.id)
        }
    }
}

object SetupFiles {
    fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "Couldn't save ${file.name}" }
        }
    }

    fun newId(): String {
        val b = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        return b.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Applies a plan through [cells], one import at a time: reads the values first, saves a restore
 * point before anything changes, writes, then reads back so success is reported only for what
 * really landed. Undo, resume and roll back go through the same cells.
 */
class SetupApplier(private val cells: SetupCells, private val store: RestoreStore, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()

    data class Outcome(
        val restoreId: String?,
        /** Cells changed, by section. */
        val changed: Map<SetupSection, Int>,
        /** Cells that couldn't be changed, by section. */
        val failed: Map<SetupSection, Int>,
    ) {
        val changedCount get() = changed.values.sum()
        val failedCount get() = failed.values.sum()
    }

    /** [providerChanged]: tied to a provider login that has changed since, so left as they are. */
    data class UndoOutcome(val reverted: Int, val changedSince: List<String>, val failed: Int, val providerChanged: Int = 0)

    /** True while an import or undo runs (a second one waits). */
    val busy: Boolean get() = lock.isLocked

    suspend fun apply(plan: SetupPlan, label: String, source: String, packageId: String): Outcome = withContext(NonCancellable) {
        lock.withLock {
            val before = cells.read(plan.changes.keys)
            val todo = plan.changes.filter { (c, v) -> !Cells.same(before[c], v) }
            if (todo.isEmpty()) return@withLock Outcome(null, emptyMap(), emptyMap())
            val sections = todo.keys.mapNotNull { plan.sectionOf[it] }.toSet()
            val point = RestorePoint(
                id = SetupFiles.newId(), createdAtMs = clock(), label = label, source = source, packageId = packageId,
                sections = sections, status = RestorePoint.Status.APPLYING,
                changes = todo.map { (c, v) -> RestorePoint.Change(c, before[c], v) },
                providers = cells.providerFingerprint(),
            )
            // Saved before anything changes: a crash from here on can be rolled back or finished.
            store.save(point)
            finish(point, todo, plan.sectionOf)
        }
    }

    private suspend fun finish(point: RestorePoint, todo: Map<String, Any?>, sectionOf: Map<String, SetupSection>): Outcome {
        val writeFailed = try { cells.write(todo) } catch (e: Exception) { todo.keys }
        val after = cells.read(todo.keys)
        val failed = todo.keys.filter { it in writeFailed || !Cells.same(after[it], todo[it]) }.toSet()
        val byCell = point.changes.associateBy { it.cell }
        val landed = todo.keys.filter { c -> !Cells.same(after[c], byCell[c]?.before) }
        if (landed.isEmpty()) {
            // Nothing changed at all: no restore point to keep.
            store.delete(point.id)
            return Outcome(null, emptyMap(), failed.groupingBy { sectionOf[it] ?: SetupSection.APPEARANCE }.eachCount())
        }
        store.save(
            point.copy(
                status = if (failed.isEmpty()) RestorePoint.Status.DONE else RestorePoint.Status.PARTIAL,
                changes = point.changes.map { RestorePoint.Change(it.cell, it.before, it.wanted, after[it.cell], true) },
                failed = failed,
            )
        )
        store.prune()
        val changed = (todo.keys - failed).groupingBy { sectionOf[it] ?: SetupSection.APPEARANCE }.eachCount()
        return Outcome(point.id, changed, failed.groupingBy { sectionOf[it] ?: SetupSection.APPEARANCE }.eachCount())
    }

    /**
     * Puts back what restore point [id] changed. Cells changed again since the import are left as
     * they are unless [alsoChangedSince]; they are listed so the person can decide.
     */
    suspend fun undo(id: String, alsoChangedSince: Boolean = false): UndoOutcome? = withContext(NonCancellable) {
        lock.withLock {
            val p = store.get(id) ?: return@withLock null
            if (!p.canUndo && p.status != RestorePoint.Status.APPLYING) return@withLock null
            revert(p, alsoChangedSince)
        }
    }

    /** Cells of [p] that were changed again after the import (and would need a second OK to undo). */
    suspend fun changedSince(p: RestorePoint): List<String> {
        val moved = providerMoved(p)
        val mine = p.changes.filter { !(moved && Cells.providerScoped(it.cell)) }
        val now = cells.read(mine.map { it.cell })
        return mine.filter { !Cells.same(now[it.cell], it.result) && !Cells.same(now[it.cell], it.before) }.map { it.cell }
    }

    /** The provider logins changed since [p] was made: its provider-scoped cells now name other things. */
    private suspend fun providerMoved(p: RestorePoint): Boolean =
        p.providers.isNotEmpty() && p.changes.any { Cells.providerScoped(it.cell) } && cells.providerFingerprint() != p.providers

    private suspend fun revert(p: RestorePoint, alsoChangedSince: Boolean): UndoOutcome {
        // Another provider login since: its channels can have the same ids, so those cells stay.
        val moved = providerMoved(p)
        val stuck = if (moved) p.changes.map { it.cell }.filter { Cells.providerScoped(it) } else emptyList()
        val now = cells.read(p.changes.map { it.cell } - stuck.toSet())
        val since = ArrayList<String>()
        val back = LinkedHashMap<String, Any?>()
        for (c in p.changes) {
            if (c.cell in stuck) continue
            val cur = now[c.cell]
            if (Cells.same(cur, c.before)) continue
            if (Cells.same(cur, c.result) || alsoChangedSince) back[c.cell] = c.before else since += c.cell
        }
        val writeFailed = if (back.isEmpty()) emptySet() else try { cells.write(back) } catch (e: Exception) { back.keys }
        val after = if (back.isEmpty()) emptyMap() else cells.read(back.keys)
        val failed = back.keys.filter { it in writeFailed || !Cells.same(after[it], back[it]) }
        val remaining = since + failed + stuck
        store.save(
            p.copy(
                status = if (remaining.isEmpty()) RestorePoint.Status.UNDONE else RestorePoint.Status.PARTLY_UNDONE,
                // What's left to undo keeps its record; cells put back drop out.
                changes = p.changes.filter { it.cell in remaining },
                failed = failed.toSet(),
            )
        )
        return UndoOutcome(back.size - failed.size, since, failed.size, stuck.size)
    }

    /** An import cut short: writes the rest of what it meant to (safe to run again). */
    suspend fun resume(id: String): Outcome? = withContext(NonCancellable) {
        lock.withLock {
            val found = store.get(id)?.takeIf { it.status == RestorePoint.Status.APPLYING } ?: return@withLock null
            // Another provider login since: what was meant for the old one isn't written to the new one.
            val p = if (providerMoved(found)) found.copy(changes = found.changes.filter { !Cells.providerScoped(it.cell) }) else found
            val todo = p.changes.associate { it.cell to it.wanted }
            finish(p, todo, p.changes.associate { it.cell to sectionOfCell(it.cell, p.sections) })
        }
    }

    /** An import cut short: puts back everything it had already changed. */
    suspend fun rollBack(id: String): UndoOutcome? = withContext(NonCancellable) {
        lock.withLock {
            val p = store.get(id)?.takeIf { it.status == RestorePoint.Status.APPLYING } ?: return@withLock null
            revert(p, alsoChangedSince = false)
        }
    }

    private fun sectionOfCell(cell: String, sections: Set<SetupSection>): SetupSection = when {
        cell.startsWith("p:") -> SetupSettings.byKey[cell.removePrefix("p:")]?.section
        cell.startsWith("f:") || cell.startsWith("d:") -> SetupSection.FAVORITES
        cell.startsWith("n:") -> SetupSection.NUMBERS
        cell == Cells.MY_CHANNELS -> SetupSection.MY_CHANNELS
        cell == Cells.MOVIE_PREFS -> SetupSection.MOVIE_PREFS
        cell.startsWith("g:") -> SetupSection.PROGRESS
        else -> null
    } ?: sections.firstOrNull() ?: SetupSection.APPEARANCE
}
