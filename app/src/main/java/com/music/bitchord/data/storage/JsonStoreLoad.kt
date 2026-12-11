package com.music.bitchord.data.storage

/**
 * A preference value which could not be decoded is not an empty store.
 * Keep its exact bytes and force the owning store read-only until recovery.
 */
internal data class JsonStoreLoad<T>(
    val value: T,
    val unreadableRaw: String? = null,
    val isReadOnly: Boolean = false,
)

internal fun <T> decodeJsonStore(
    raw: String?,
    emptyValue: T,
    decode: (String) -> T,
): JsonStoreLoad<T> {
    if (raw == null) return JsonStoreLoad(value = emptyValue)
    return try {
        JsonStoreLoad(value = decode(raw))
    } catch (_: Exception) {
        JsonStoreLoad(
            value = emptyValue,
            unreadableRaw = raw,
            isReadOnly = true,
        )
    }
}
