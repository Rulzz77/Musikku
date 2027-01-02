package com.music.bitchord.data

import java.util.LinkedHashMap

/**
 * A small, synchronized access-order cache for data that is cheap to rebuild.
 *
 * Reading an entry makes it recently used. When the configured ceiling is
 * crossed, only the least-recently-used entry is removed. This avoids the
 * latency spikes caused by clearing an entire cache when it fills up.
 */
class BoundedLruCache<K : Any, V : Any>(
    private val maxEntries: Int,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    private val entries = LinkedHashMap<K, V>(maxEntries, 0.75f, true)

    @Synchronized
    operator fun get(key: K): V? = entries[key]

    @Synchronized
    operator fun set(key: K, value: V) {
        entries[key] = value
        while (entries.size > maxEntries) {
            val eldest = entries.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
    }

    @Synchronized
    fun containsKey(key: K): Boolean = entries.containsKey(key)

    @Synchronized
    fun remove(key: K): V? = entries.remove(key)

    /**
     * Removes [key] only when its current value still equals [expectedValue].
     *
     * Useful when an asynchronous operation invalidates an entry it previously read:
     * a newer value installed under the same key must survive that stale invalidation.
     */
    @Synchronized
    fun remove(key: K, expectedValue: V): Boolean {
        if (entries[key] != expectedValue) return false
        entries.remove(key)
        return true
    }

    @Synchronized
    fun clear() = entries.clear()

    @get:Synchronized
    val size: Int
        get() = entries.size

    @Synchronized
    fun firstKeyMatching(predicate: (K, V) -> Boolean): K? =
        entries.entries.firstOrNull { (key, value) -> predicate(key, value) }?.key
}
