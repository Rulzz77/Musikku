package com.music.bitchord.data.spotify

import com.music.bitchord.data.model.Song

/**
 * A confirmed Spotify-to-YouTube Music mapping stored by the platform layer.
 *
 * [cacheKey] includes the normalized language suffix when one was selected.
 * The list passed to [SpotifyImportMatchCachePersistence.save] is ordered
 * oldest-to-newest so restoring it also restores the LRU eviction order.
 */
data class SpotifyImportCachedMatch(
    val cacheKey: String,
    val song: Song,
    /** True only when the listener explicitly chose this replacement. */
    val manual: Boolean = false,
)

/**
 * Opaque platform snapshot used only to roll back a failed multi-store restore.
 * It preserves unreadable preference bytes and recovery markers without making
 * the shared importer depend on Android storage APIs.
 */
data class SpotifyImportMatchCachePersistenceSnapshot(val platformState: Any)

/**
 * Platform-owned storage for the import matcher cache.
 *
 * The shared matcher deliberately knows nothing about Android preferences or
 * desktop files. Android installs its SharedPreferences implementation at
 * application startup; other JVM hosts can keep the process-local default.
 */
interface SpotifyImportMatchCachePersistence {
    fun load(): List<SpotifyImportCachedMatch>
    fun save(entries: List<SpotifyImportCachedMatch>)
    fun isReadable(): Boolean = true

    /** Captures the exact platform state before a transactional Backup restore. */
    fun snapshot(): SpotifyImportMatchCachePersistenceSnapshot? = null

    /** Restores a snapshot produced by [snapshot] after a later store failed. */
    fun restoreSnapshot(snapshot: SpotifyImportMatchCachePersistenceSnapshot): Boolean = false

    /** Explicit user-confirmed restore; implementations may replace a quarantined store. */
    fun replace(entries: List<SpotifyImportCachedMatch>): Boolean =
        runCatching { save(entries) }.isSuccess
}

/**
 * Small LRU cache for confirmed Spotify -> YouTube Music matches.
 *
 * Only positive, identified Spotify tracks are cached. Misses are deliberately
 * not cached so a later retry can recover from a transient search failure or
 * newly available catalogue result.
 *
 * Persisting every single track can rewrite hundreds of rows during a large
 * import. The cache therefore checkpoints in small batches and lets the
 * importer flush at the end (or when the user selects a manual replacement).
 */
internal class SpotifyImportMatchCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val entries = LinkedHashMap<String, Song>(16, 0.75f, true)

    private val manualKeys = LinkedHashSet<String>()
    private var persistence: SpotifyImportMatchCachePersistence? = null
    private var putsSinceCheckpoint = 0

    init {
        require(maxEntries > 0) { "Maximum cache size must be greater than zero" }
    }

    fun get(spotifyId: String?, language: String? = null): Song? {
        val key = cacheKey(spotifyId, language) ?: return null
        return synchronized(entries) { entries[key] }
    }

    fun put(
        spotifyId: String?,
        song: Song,
        language: String? = null,
        manual: Boolean = false,
    ) {
        val key = cacheKey(spotifyId, language) ?: return
        if (song.videoId.isBlank()) return
        synchronized(entries) {
            // A fresh automatic guess must never replace a deliberate listener choice.
            if (key in manualKeys && !manual) return
            entries[key] = song
            if (manual) manualKeys.add(key)
            trimToCapacity()
            putsSinceCheckpoint++
            if (putsSinceCheckpoint >= PERSIST_EVERY_INSERTS) persistLocked()
        }
    }

    /** Manual decisions only: automatic matches can be recomputed and are not portable user data. */
    fun manualMatchesSnapshot(): List<SpotifyImportCachedMatch> = synchronized(entries) {
        entries.entries.mapNotNull { (key, song) ->
            if (key in manualKeys) SpotifyImportCachedMatch(key, song, manual = true) else null
        }
    }

    /**
     * Restores only listener-confirmed replacements. In merge mode, existing
     * manual choices on this device win; imported choices replace automatic
     * cache entries for the same key.
     */
    fun restoreManualMatches(
        incoming: List<SpotifyImportCachedMatch>,
        merge: Boolean,
    ) {
        synchronized(entries) {
            if (!merge) {
                manualKeys.toList().forEach(entries::remove)
                manualKeys.clear()
            }
            incoming.filter { it.manual && it.cacheKey.isNotBlank() && it.song.videoId.isNotBlank() }
                .forEach { item ->
                    if (merge && item.cacheKey in manualKeys) return@forEach
                    entries[item.cacheKey] = item.song
                    manualKeys.add(item.cacheKey)
                }
            trimToCapacity()
            putsSinceCheckpoint = PERSIST_EVERY_INSERTS
            persistReplacementLocked()
        }
    }

    /**
     * Loads the platform's persisted entries once and keeps any newer in-memory
     * values if a host attaches storage after matching has already started.
     */
    fun attachPersistence(storage: SpotifyImportMatchCachePersistence) {
        synchronized(entries) {
            val inMemory = entries.entries.map {
                SpotifyImportCachedMatch(it.key, it.value, manual = it.key in manualKeys)
            }
            persistence = storage
            val restored = runCatching { storage.load() }.getOrDefault(emptyList())
            entries.clear()
            manualKeys.clear()

            fun restoreEntry(entry: SpotifyImportCachedMatch) {
                if (entry.cacheKey.isBlank() || entry.song.videoId.isBlank()) return
                if (entry.cacheKey in manualKeys && !entry.manual) return
                entries[entry.cacheKey] = entry.song
                if (entry.manual) manualKeys.add(entry.cacheKey)
                manualKeys.retainAll(entries.keys)
            }

            retainManualAndRecentAutomatic(restored, maxEntries).forEach(::restoreEntry)
            inMemory.forEach(::restoreEntry)
            trimToCapacity()
            putsSinceCheckpoint = 0
            if (inMemory.isNotEmpty()) persistLocked()
        }
    }

    /** Flushes any matches added since the last checkpoint. */
    fun flush() {
        synchronized(entries) { persistLocked() }
    }

    internal fun clear() {
        synchronized(entries) {
            entries.clear()
            manualKeys.clear()
            persistLocked()
        }
    }

    internal fun size(): Int = synchronized(entries) { entries.size }

    fun hasUnreadablePersistence(): Boolean = synchronized(entries) {
        persistence?.isReadable() == false
    }

    /** Captures the platform-owned bytes and recovery flags without decoding them. */
    fun persistenceSnapshot(): SpotifyImportMatchCachePersistenceSnapshot? =
        synchronized(entries) { persistence?.snapshot() }

    /** Restores the exact persisted state after the rest of Backup has rolled back. */
    fun restorePersistenceSnapshot(snapshot: SpotifyImportMatchCachePersistenceSnapshot?): Boolean =
        synchronized(entries) {
            val target = persistence
            when {
                target == null -> snapshot == null
                snapshot == null -> false
                else -> target.restoreSnapshot(snapshot)
            }
        }

    /**
     * Keep every listener-confirmed choice and only the newest automatic
     * guesses that fit the remaining cache budget.
     */
    private fun retainManualAndRecentAutomatic(
        candidates: List<SpotifyImportCachedMatch>,
        capacity: Int,
    ): List<SpotifyImportCachedMatch> {
        val manualCount = candidates.count { it.manual }
        val automaticCount = candidates.size - manualCount
        val automaticCapacity = (capacity - manualCount).coerceAtLeast(0)
        val automaticToSkip = (automaticCount - automaticCapacity).coerceAtLeast(0)
        var automaticIndex = 0
        return candidates.filter { entry ->
            if (entry.manual) true else automaticIndex++ >= automaticToSkip
        }
    }

    /**
     * Automatic guesses are disposable; a listener's explicit replacement is
     * not. Evict the oldest automatic row first and keep manual rows even when
     * they temporarily take the cache above its nominal capacity.
     */
    private fun trimToCapacity() {
        while (entries.size > maxEntries) {
            val oldestAutomatic = entries.keys.firstOrNull { it !in manualKeys } ?: break
            entries.remove(oldestAutomatic)
        }
        manualKeys.retainAll(entries.keys)
    }

    private fun persistReplacementLocked() {
        val target = persistence ?: return
        val snapshot = entries.entries.map { (key, song) ->
            SpotifyImportCachedMatch(cacheKey = key, song = song, manual = key in manualKeys)
        }
        check(runCatching { target.replace(snapshot) }.getOrDefault(false)) {
            "Could not persist restored Spotify match corrections"
        }
        putsSinceCheckpoint = 0
    }

    private fun persistLocked() {
        val target = persistence ?: return
        val snapshot = entries.entries.map { (key, song) ->
            SpotifyImportCachedMatch(cacheKey = key, song = song, manual = key in manualKeys)
        }
        runCatching { target.save(snapshot) }
            .onSuccess { putsSinceCheckpoint = 0 }
    }

    private fun cacheKey(spotifyId: String?, language: String?): String? {
        val id = spotifyId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val lang = language?.trim()?.takeIf {
            it.isNotEmpty() &&
                !it.equals("No Preference", ignoreCase = true) &&
                !it.equals("Multilingual", ignoreCase = true)
        }?.lowercase()
        return if (lang == null) id else "$id|$lang"
    }

    private companion object {
        const val DEFAULT_MAX_ENTRIES = 512
        const val PERSIST_EVERY_INSERTS = 16
    }
}
