package com.music.bitchord.data.storage

/**
 * Outcome of a best-effort cache cleanup. A cache entry can be temporarily
 * locked by an active player, so callers must not report a full cleanup
 * unless every requested entry was removed.
 */
data class CacheClearResult(
    val totalEntries: Int,
    val removedEntries: Int,
    val failedEntries: Int,
) {
    val isComplete: Boolean
        get() = failedEntries == 0
}

/** Attempts every entry and reports failures instead of silently claiming success. */
internal fun clearCacheEntries(
    keys: Iterable<String>,
    removeEntry: (String) -> Unit,
): CacheClearResult {
    var total = 0
    var removed = 0
    var failed = 0

    keys.forEach { key ->
        total++
        try {
            removeEntry(key)
            removed++
        } catch (_: Exception) {
            failed++
        }
    }

    return CacheClearResult(
        totalEntries = total,
        removedEntries = removed,
        failedEntries = failed,
    )
}
