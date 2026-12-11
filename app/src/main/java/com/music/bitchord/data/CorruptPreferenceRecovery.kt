package com.music.bitchord.data

import android.content.SharedPreferences

private const val MAX_CORRUPT_PREFERENCE_SNAPSHOTS = 5

/**
 * Finds a durable recovery slot for an unreadable SharedPreferences JSON value.
 * An identical payload is not copied twice, and existing recovery snapshots
 * are never overwritten. A full recovery set fails closed instead.
 */
internal fun findCorruptPreferenceRecoveryKey(
    existingValues: Map<String, *>,
    storageKey: String,
    raw: String,
): String? {
    for (index in 1..MAX_CORRUPT_PREFERENCE_SNAPSHOTS) {
        val candidate = "$storageKey.recovery.$index"
        if (!existingValues.containsKey(candidate) || existingValues[candidate] == raw) {
            return candidate
        }
    }
    return null
}

/** Commits an exact copy before a store is allowed to replace malformed data. */
internal fun SharedPreferences.preserveCorruptSnapshot(storageKey: String, raw: String): Boolean =
    runCatching {
        val currentValues = all
        val key = findCorruptPreferenceRecoveryKey(currentValues, storageKey, raw)
        when {
            key == null -> false
            currentValues[key] == raw -> true
            else -> edit().putString(key, raw).commit()
        }
    }.getOrDefault(false)

/** The fixed marker keeps the current bad payload; older marker values rotate into bounded slots. */
internal data class CorruptRecoveryRotation(
    val previousSnapshot: String?,
    val currentSnapshot: String?,
)

internal fun planCorruptRecoveryRotation(
    existingSnapshot: String?,
    currentSnapshot: String,
): CorruptRecoveryRotation = when (existingSnapshot) {
    null -> CorruptRecoveryRotation(previousSnapshot = null, currentSnapshot = currentSnapshot)
    currentSnapshot -> CorruptRecoveryRotation(previousSnapshot = null, currentSnapshot = null)
    else -> CorruptRecoveryRotation(previousSnapshot = existingSnapshot, currentSnapshot = currentSnapshot)
}
