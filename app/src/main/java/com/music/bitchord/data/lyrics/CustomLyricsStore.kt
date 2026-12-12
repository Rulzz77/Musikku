package com.music.bitchord.data.lyrics

import java.io.File
import java.security.MessageDigest

/**
 * A listener's private lyrics override, stored separately from Community TTML.
 * Filenames are hashes of track ids, so arbitrary source ids and local URIs
 * never become path components.
 */
internal object CustomLyricsStore {
    fun save(filesDir: File, trackId: String, raw: String): Boolean {
        if (trackId.isBlank()) return false
        val bytes = raw.removePrefix("\uFEFF").toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > CustomLyrics.MAX_BYTES) return false
        if (CustomLyrics.parse(raw) == null) return false

        val destination = fileFor(filesDir, trackId)
        val parent = destination.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val temporary = File(parent, destination.name + ".tmp")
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

    fun readRaw(filesDir: File, trackId: String): String? {
        if (trackId.isBlank()) return null
        val file = fileFor(filesDir, trackId)
        if (!file.isFile || file.length() !in 1..CustomLyrics.MAX_BYTES.toLong()) return null
        return runCatching { file.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.takeIf { CustomLyrics.parse(it) != null }
    }

    fun read(filesDir: File, trackId: String): List<LyricLine>? =
        readRaw(filesDir, trackId)?.let { CustomLyrics.parse(it)?.lines }

    fun has(filesDir: File, trackId: String): Boolean =
        trackId.isNotBlank() && fileFor(filesDir, trackId).let {
            it.isFile && it.length() in 1..CustomLyrics.MAX_BYTES.toLong()
        }

    fun remove(filesDir: File, trackId: String): Boolean {
        if (trackId.isBlank()) return false
        val file = fileFor(filesDir, trackId)
        return !file.exists() || file.delete()
    }

    internal fun fileFor(filesDir: File, trackId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        return File(File(filesDir, "custom-lyrics"), "$digest.lrc")
    }
}
