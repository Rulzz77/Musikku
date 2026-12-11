package com.music.bitchord.data.lyrics

import java.io.File
import java.security.MessageDigest

/**
 * Per-track local overrides imported by the listener.
 *
 * The original TTML is kept rather than flattening it to LRC so the shared
 * parser can retain syllable timing, background vocals, duet agents,
 * transliterations, and song-part metadata on every playback.
 */
internal object CommunityTtmlLyricsStore {
    const val MAX_TTML_BYTES = 1_048_576

    fun save(filesDir: File, trackId: String, ttml: String): Boolean {
        val bytes = ttml.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_TTML_BYTES) return false
        if (parse(ttml) == null) return false

        val destination = fileFor(filesDir, trackId)
        val parent = destination.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val temporary = File(parent, "${destination.name}.tmp")

        return try {
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
            destination.isFile && destination.length() == bytes.size.toLong()
        } catch (_: Exception) {
            false
        } finally {
            temporary.delete()
        }
    }

    fun read(filesDir: File, trackId: String): List<LyricLine>? {
        val file = fileFor(filesDir, trackId)
        if (!file.isFile || file.length() !in 1..MAX_TTML_BYTES.toLong()) return null
        val ttml = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return parse(ttml)
    }

    /** Original local document, for an explicit community contribution. */
    fun readRaw(filesDir: File, trackId: String): String? {
        val file = fileFor(filesDir, trackId)
        if (!file.isFile || file.length() !in 1..MAX_TTML_BYTES.toLong()) return null
        val ttml = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return ttml.takeIf { parse(it) != null }
    }

    fun has(filesDir: File, trackId: String): Boolean =
        fileFor(filesDir, trackId).let { it.isFile && it.length() in 1..MAX_TTML_BYTES.toLong() }

    fun remove(filesDir: File, trackId: String): Boolean {
        val file = fileFor(filesDir, trackId)
        return !file.exists() || file.delete()
    }


    /**
     * Shared downloads are kept apart from listener imports. Removing a local
     * import must never delete a community contribution, and a community
     * response must never replace the user's own TTML.
     */
    fun readSharedCache(filesDir: File, trackId: String): List<LyricLine>? {
        val file = sharedCacheFileFor(filesDir, trackId)
        if (!file.isFile || file.length() !in 1..MAX_TTML_BYTES.toLong()) return null
        val ttml = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return parse(ttml)
    }

    /** Creates a remote cache entry only if there is no cache for this track yet. */
    fun saveSharedCacheIfAbsent(filesDir: File, trackId: String, ttml: String): Boolean =
        synchronized(sharedCacheLock) {
            val bytes = ttml.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > MAX_TTML_BYTES || parse(ttml) == null) return@synchronized false

            val destination = sharedCacheFileFor(filesDir, trackId)
            if (destination.exists()) return@synchronized false
            val parent = destination.parentFile ?: return@synchronized false
            if (!parent.exists() && !parent.mkdirs()) return@synchronized false
            val temporary = File(parent, destination.name + ".tmp")
            try {
                temporary.writeBytes(bytes)
                if (!temporary.renameTo(destination)) {
                    if (destination.exists()) return@synchronized false
                    temporary.copyTo(destination, overwrite = false)
                    temporary.delete()
                }
                destination.isFile && destination.length() == bytes.size.toLong()
            } catch (_: Exception) {
                false
            } finally {
                temporary.delete()
            }
        }

    private const val SHARED_CACHE_REFRESH_INTERVAL_MS = 5 * 60 * 1000L

    /** A community cache is refreshed at least every five minutes on next lookup. */
    fun shouldRefreshSharedCache(
        filesDir: File,
        trackId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(sharedCacheLock) {
        val file = sharedCacheFileFor(filesDir, trackId)
        !file.isFile || nowMs - file.lastModified() >= SHARED_CACHE_REFRESH_INTERVAL_MS
    }

    /** Replaces a stale community copy only when the approved server version changed. */
    fun refreshSharedCacheIfChanged(filesDir: File, trackId: String, ttml: String): Boolean =
        synchronized(sharedCacheLock) {
            val bytes = ttml.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > MAX_TTML_BYTES || parse(ttml) == null) return@synchronized false

            val destination = sharedCacheFileFor(filesDir, trackId)
            val parent = destination.parentFile ?: return@synchronized false
            if (!parent.exists() && !parent.mkdirs()) return@synchronized false

            if (destination.isFile) {
                val current = runCatching { destination.readBytes() }.getOrNull()
                if (current != null && current.contentEquals(bytes)) {
                    destination.setLastModified(System.currentTimeMillis())
                    return@synchronized false
                }
            }

            val temporary = File(parent, destination.name + ".refresh.tmp")
            try {
                temporary.writeBytes(bytes)
                if (!temporary.renameTo(destination)) {
                    temporary.copyTo(destination, overwrite = true)
                    temporary.delete()
                }
                destination.isFile && destination.length() == bytes.size.toLong()
            } catch (_: Exception) {
                false
            } finally {
                temporary.delete()
            }
        }

    /** Hashing the provider ID keeps arbitrary track IDs out of filesystem paths. */
    internal fun fileFor(filesDir: File, trackId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        return File(File(filesDir, "community-lyrics"), "$digest.ttml")
    }

    private val sharedCacheLock = Any()

    private fun sharedCacheFileFor(filesDir: File, trackId: String): File {
        val local = fileFor(filesDir, trackId)
        return File(File(filesDir, "community-lyrics-shared-cache"), local.name)
    }

    private fun parse(ttml: String): List<LyricLine>? {
        if (ttml.isBlank() || ttml.toByteArray(Charsets.UTF_8).size > MAX_TTML_BYTES) return null
        val parsed = TtmlLyrics.parse(ttml)
        return parsed.takeIf { lines -> lines.any { it.text.isNotBlank() } }
    }
}
