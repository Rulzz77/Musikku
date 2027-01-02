package com.music.bitchord.data.innertube

import java.util.LinkedHashMap

/**
 * Bounded, access-ordered storage for SABR bootstraps.
 *
 * A video can have more than one valid bootstrap while an earlier DataSource is
 * still reading or may reopen for a seek. The pair of videoId and sessionId is
 * therefore the identity; a new bootstrap must never overwrite an older one.
 */
internal class SabrSessionStore<T : Any>(
    private val maxEntries: Int,
) {
    private data class Key(
        val videoId: String,
        val sessionId: String,
    )

    init {
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    private val entries = LinkedHashMap<Key, T>(maxEntries, 0.75f, true)

    @Synchronized
    fun put(videoId: String, sessionId: String, value: T) {
        entries[Key(videoId, sessionId)] = value
        while (entries.size > maxEntries) {
            val eldest = entries.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
    }

    /** Reading a session refreshes it, matching StreamResolver's recent-URL LRU. */
    @Synchronized
    fun get(videoId: String, sessionId: String): T? =
        entries[Key(videoId, sessionId)]

    @Synchronized
    fun remove(videoId: String, sessionId: String): T? =
        entries.remove(Key(videoId, sessionId))

    @Synchronized
    fun clear() = entries.clear()

    @get:Synchronized
    val size: Int
        get() = entries.size
}
