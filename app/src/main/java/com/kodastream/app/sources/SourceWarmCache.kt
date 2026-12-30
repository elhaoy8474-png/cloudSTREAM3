package com.kodastream.app.sources

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json

/**
 * Two tiers for resolved source lists: an in-memory LRU for the page he is on,
 * and one small JSON file per title so a list survives leaving the page or the
 * process being killed.
 *
 * Nothing older than [ttlMs] is ever served. A provider link is a signed url
 * with its own lifetime, so a stale copy is worse than a fresh lookup: the
 * expiry is what keeps "instant" from meaning "broken".
 */
internal class SourceWarmCache(
    dir: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = SOURCE_TTL_MS,
    private val maxMemoryEntries: Int = SOURCE_MEMORY_LIMIT,
    private val maxDiskEntries: Int = SOURCE_DISK_LIMIT,
    private val maxDiskAgeMs: Long = SOURCE_DISK_MAX_AGE_MS,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()

    /** Access-ordered, so the entry he keeps coming back to is the last one evicted. */
    private val memory = LinkedHashMap<String, CachedSources>(16, 0.75f, true)
    private val store: File? = dir?.let { root ->
        File(root, "sources").also { folder -> runCatching { folder.mkdirs() } }
    }

    /** Memory only: no disk read, safe to call from a composable. */
    fun inMemory(key: String): CachedSources? = synchronized(lock) {
        val entry = memory[key] ?: return@synchronized null
        if (isFresh(entry)) {
            entry
        } else {
            memory.remove(key)
            null
        }
    }

    /** Memory first, then the file this title was stored in. */
    fun peek(key: String): CachedSources? {
        inMemory(key)?.let { return it }
        val file = fileFor(key) ?: return null
        val stored = synchronized(lock) {
            if (!file.exists()) return@synchronized null
            val parsed = runCatching {
                json.decodeFromString(CachedSources.serializer(), file.readText())
            }.getOrNull()
            if (parsed == null || parsed.key != key || !isFresh(parsed)) {
                // A half-written or expired file is worse than none: drop it.
                runCatching { file.delete() }
                null
            } else {
                parsed
            }
        } ?: return null
        synchronized(lock) { remember(stored) }
        return stored
    }

    fun put(entry: CachedSources) {
        synchronized(lock) {
            remember(entry)
            fileFor(entry.key)?.let { file -> write(file, entry) }
            prune()
        }
    }

    fun invalidate(key: String) {
        synchronized(lock) {
            memory.remove(key)
            fileFor(key)?.let { file -> runCatching { file.delete() } }
        }
    }

    /** Drop expired files; called on every write, so the folder cannot grow for ever. */
    fun sweep() {
        synchronized(lock) { prune() }
    }

    /** How many titles are held in memory, for tests. */
    fun memorySize(): Int = synchronized(lock) { memory.size }

    /** How many files are on disk, for tests. */
    fun diskSize(): Int = synchronized(lock) { diskFiles().size }

    private fun remember(entry: CachedSources) {
        memory.remove(entry.key)
        memory[entry.key] = entry
        while (memory.size > maxMemoryEntries) {
            val eldest = memory.keys.firstOrNull() ?: break
            memory.remove(eldest)
        }
    }

    private fun write(file: File, entry: CachedSources) {
        val temp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            temp.writeText(json.encodeToString(CachedSources.serializer(), entry))
            // A rename is atomic on the same filesystem, so a reader never sees
            // half a file. Some storage refuses it; then write in place.
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) {
                    file.writeText(temp.readText())
                    temp.delete()
                }
            }
        }.onFailure {
            runCatching { temp.delete() }
        }
    }

    private fun prune() {
        val files = diskFiles()
        if (files.isEmpty()) return
        val now = clock()
        val expired = files.filter { now - it.lastModified() > maxDiskAgeMs }
        expired.forEach { file -> runCatching { file.delete() } }
        val kept = files.filterNot { it in expired }
        if (kept.size > maxDiskEntries) {
            kept.sortedBy { it.lastModified() }
                .take(kept.size - maxDiskEntries)
                .forEach { file -> runCatching { file.delete() } }
        }
    }

    private fun diskFiles(): List<File> {
        val folder = store ?: return emptyList()
        return folder.listFiles()
            ?.filter { file -> file.isFile && file.name.endsWith(".json") }
            .orEmpty()
    }

    private fun isFresh(entry: CachedSources): Boolean {
        val age = clock() - entry.resolvedAtMs
        // A clock that jumped backwards must not make an old list look new.
        return age in 0..ttlMs
    }

    private fun fileFor(key: String): File? {
        val folder = store ?: return null
        return File(folder, hashOf(key) + ".json")
    }

    companion object {
        fun hashOf(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}

/** How long a resolved list may be reused before a fresh lookup is needed. */
internal const val SOURCE_TTL_MS: Long = 15 * 60 * 1000L
internal const val SOURCE_MEMORY_LIMIT: Int = 24
internal const val SOURCE_DISK_LIMIT: Int = 120
internal const val SOURCE_DISK_MAX_AGE_MS: Long = 6 * 60 * 60 * 1000L
internal const val SOURCE_CACHE_VERSION: Int = 1
