package tribixbite.cleverkeys.quick

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * On-device Most-Recently-Used (MRU) candidate promoter for Quick 3 / Quick 5 (速成).
 *
 * Tracks the user's most recently selected candidates per Quick code (e.g. `"ru" -> ["嘅", "啱"]`)
 * and per association head (e.g. `"@香" -> ["蕉", "港"]`), promoting them to the front of
 * candidate lists on subsequent lookups.
 *
 * Pure JVM (no Android dependencies) and thread-safe. Disk persistence is optional and runs
 * asynchronously on a single background thread so keystrokes never block on I/O.
 */
class QuickMruStore(
    private val storageFile: File? = null,
    private val maxCandidatesPerKey: Int = DEFAULT_MAX_CANDIDATES_PER_KEY,
    private val maxKeys: Int = DEFAULT_MAX_KEYS,
    private val asyncPersist: Boolean = true,
) {
    // Access-ordered LinkedHashMap so least-recently-used keys are evicted first.
    private val map = LinkedHashMap<String, MutableList<String>>(64, 0.75f, true)
    private val lock = Any()
    private var loaded = false
    private val ioExecutor: ExecutorService? = if (storageFile != null && asyncPersist) {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "QuickMruIO").apply { isDaemon = true }
        }
    } else null

    /** Load persisted entries from [storageFile] once (safe to call multiple times). */
    fun ensureLoaded() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val file = storageFile ?: return
            if (!file.isFile) return
            try {
                file.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        val parts = line.split('\t')
                        if (parts.size < 2) continue
                        val key = parts[0]
                        if (key.isEmpty()) continue
                        val cands = parts.drop(1).filter { it.isNotEmpty() }.take(maxCandidatesPerKey)
                        if (cands.isNotEmpty()) {
                            map[key] = cands.toMutableList()
                            trimToMaxKeysLocked()
                        }
                    }
                }
            } catch (_: Exception) {
                // Corrupt or unreadable MRU file: ignore gracefully rather than crashing IME.
            }
        }
    }

    /**
     * Reorder [candidates] by promoting any MRU entries recorded for [key] to the front
     * (preserving MRU order among promoted entries and original table order for the rest).
     * Only entries present in [candidates] are promoted, so cross-version differences
     * (Quick 3 vs Quick 5) never inject invalid candidates.
     */
    fun promote(key: String, candidates: List<String>): List<String> {
        if (candidates.size <= 1 || key.isEmpty()) return candidates
        ensureLoaded()
        val mru: List<String> = synchronized(lock) {
            map[key]?.toList() ?: return candidates
        }
        if (mru.isEmpty()) return candidates

        val candSet = candidates.toHashSet()
        val promoted = ArrayList<String>(candidates.size)
        val used = HashSet<String>(mru.size * 2)
        for (item in mru) {
            if (item in candSet && used.add(item)) {
                promoted.add(item)
            }
        }
        if (promoted.isEmpty()) return candidates
        for (item in candidates) {
            if (item !in used) {
                promoted.add(item)
            }
        }
        return promoted
    }

    /** Record [candidate] as the most recently selected choice for [key]. */
    fun record(key: String, candidate: String) {
        if (key.isEmpty() || candidate.isEmpty()) return
        if (key.indexOf('\t') >= 0 || key.indexOf('\n') >= 0 ||
            candidate.indexOf('\t') >= 0 || candidate.indexOf('\n') >= 0
        ) {
            return
        }
        ensureLoaded()
        val snapshot: List<Pair<String, List<String>>>? = synchronized(lock) {
            val list = map.getOrPut(key) { mutableListOf() }
            list.remove(candidate)
            list.add(0, candidate)
            while (list.size > maxCandidatesPerKey) {
                list.removeAt(list.size - 1)
            }
            trimToMaxKeysLocked()
            if (storageFile != null) {
                map.entries.map { it.key to it.value.toList() }
            } else null
        }
        if (snapshot != null) {
            scheduleWrite(snapshot)
        }
    }

    /** Clear all MRU entries from memory and delete the backing file if present. */
    fun clear() {
        synchronized(lock) {
            map.clear()
            loaded = true
        }
        val file = storageFile ?: return
        val task = Runnable {
            try {
                file.delete()
            } catch (_: Exception) {
            }
        }
        if (ioExecutor != null) ioExecutor.execute(task) else task.run()
    }

    fun shutdown() {
        ioExecutor?.shutdown()
    }

    private fun trimToMaxKeysLocked() {
        while (map.size > maxKeys) {
            val eldest = map.entries.iterator().next().key
            map.remove(eldest)
        }
    }

    private fun scheduleWrite(snapshot: List<Pair<String, List<String>>>) {
        val file = storageFile ?: return
        val writeTask = Runnable {
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                    for ((k, vals) in snapshot) {
                        writer.write(k)
                        for (v in vals) {
                            writer.write('\t'.code)
                            writer.write(v)
                        }
                        writer.newLine()
                    }
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            } catch (_: Exception) {
                // Best-effort persistence: never disrupt typing.
            }
        }
        if (ioExecutor != null) ioExecutor.execute(writeTask) else writeTask.run()
    }

    companion object {
        const val DEFAULT_MAX_CANDIDATES_PER_KEY = 6
        const val DEFAULT_MAX_KEYS = 1000
        const val ASSOC_PREFIX = "@"
    }
}
