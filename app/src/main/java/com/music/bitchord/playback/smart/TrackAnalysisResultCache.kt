package com.music.bitchord.playback.smart

/**
 * Access-ordered in-memory results cache.
 *
 * Full analyses are persisted by [AnalysisStore], so the playback service does not
 * need to retain every large energy/vocal curve for the lifetime of a long session.
 * In-flight tracks are pinned by the owner; stale provisional markers are removed on eviction.
 */
internal class TrackAnalysisResultCache(
    private val maxEntries: Int,
    private val isPinned: (String) -> Boolean = { false },
    private val onEvicted: (String) -> Unit = {},
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, TrackAnalysis>(16, 0.75f, true)

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    operator fun get(trackId: String): TrackAnalysis? = synchronized(lock) {
        entries[trackId]
    }

    operator fun set(trackId: String, analysis: TrackAnalysis) {
        synchronized(lock) {
            entries[trackId] = analysis
            trimLocked()
        }
    }

    fun putIfAbsent(trackId: String, analysis: TrackAnalysis): TrackAnalysis? = synchronized(lock) {
        val existing = entries[trackId]
        if (existing != null) {
            existing
        } else {
            entries[trackId] = analysis
            trimLocked()
            null
        }
    }

    fun containsKey(trackId: String): Boolean = synchronized(lock) {
        entries.containsKey(trackId)
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun trim() {
        synchronized(lock) { trimLocked() }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun trimLocked() {
        while (entries.size > maxEntries) {
            val iterator = entries.entries.iterator()
            var removed = false
            while (iterator.hasNext()) {
                val candidate = iterator.next().key
                if (!isPinned(candidate)) {
                    iterator.remove()
                    onEvicted(candidate)
                    removed = true
                    break
                }
            }
            // All retained entries are active/provisional. Allow a temporary
            // overflow rather than evicting data the current transition needs.
            if (!removed) break
        }
    }
}
