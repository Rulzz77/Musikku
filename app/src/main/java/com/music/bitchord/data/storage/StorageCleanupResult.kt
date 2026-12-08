package com.music.bitchord.data.storage

/**
 * Outcome of a best-effort cache cleanup.
 *
 * Cache entries can be locked while the player is reading them. Those failures
 * must be reported instead of being presented as a successful full cleanup.
 */
internal data class StorageCleanupResult(
    val attempted: Int,
    val removed: Int,
    val failed: Int,
) {
    val isComplete: Boolean
        get() = failed == 0
}

/**
 * Tries every resource even when one is currently in use or cannot be deleted.
 * The caller is responsible for taking a stable snapshot of [resources] first.
 */
internal fun <T> clearStorageResources(
    resources: Iterable<T>,
    removeResource: (T) -> Unit,
): StorageCleanupResult {
    var attempted = 0
    var removed = 0
    var failed = 0

    resources.forEach { resource ->
        attempted++
        try {
            removeResource(resource)
            removed++
        } catch (_: Exception) {
            failed++
        }
    }

    return StorageCleanupResult(
        attempted = attempted,
        removed = removed,
        failed = failed,
    )
}
