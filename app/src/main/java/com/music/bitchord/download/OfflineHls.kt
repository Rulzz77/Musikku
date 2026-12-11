package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.WORD_LYRICS_FIELD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * An offline copy of an unencrypted HLS media playlist.  This deliberately
 * keeps fMP4 samples untouched: Media3's HLS reader is the same one that
 * plays the network stream, and therefore supports codecs MediaMuxer cannot
 * put in a fresh MP4 (notably FLAC and Dolby variants).
 */
internal object OfflineHls {
    /** Remove an abandoned HLS/DASH package when the user cancels its download. */
    fun discard(context: Context, id: String) {
        File(File(context.filesDir, "offline-hls"), id.hashCode().toUInt().toString(16))
            .deleteRecursively()
    }

    suspend fun save(
        context: Context,
        id: String,
        url: String,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit,
        lyrics: LyricsTag.Embeddable?,
        artwork: MediaTagger.Artwork?,
    ): Uri = withContext(Dispatchers.IO) {
        val root = File(File(context.filesDir, "offline-hls"), id.hashCode().toUInt().toString(16))
        if (!root.exists() && !root.mkdirs()) error("Could not create offline HLS package")
        try {
            fun request(target: String) = Request.Builder().url(target).apply {
                headers.forEach { (name, value) -> header(name, value) }
            }.build()
            val playlist = Http.client.newCall(request(url)).execute().use { response ->
                if (response.code == 408 || response.code == 425 || response.code == 429 || response.code >= 500) {
                    throw IOException("Temporary HLS playlist response (HTTP ${response.code})")
                }
                if (!response.isSuccessful) error("HLS playlist failed (HTTP ${response.code})")
                response.body?.string() ?: error("Empty HLS playlist")
            }
            if (!playlist.startsWith("#EXTM3U")) error("Invalid HLS playlist")
            if (playlist.contains("#EXT-X-KEY:") && !playlist.contains("METHOD=NONE")) {
                error("Encrypted HLS cannot be saved")
            }
            val marker = File(root, ".resume-manifest")
            val fingerprint = MessageDigest.getInstance("SHA-256")
                .digest(playlist.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            if (!marker.isFile || runCatching { marker.readText() }.getOrNull() != fingerprint) {
                root.listFiles().orEmpty().forEach { it.deleteRecursively() }
                marker.writeText(fingerprint)
            }
            val base = url.toHttpUrlOrNull() ?: error("Invalid HLS URL")
            val references = playlist.lineSequence().map(String::trim).filter {
                it.isNotEmpty() && !it.startsWith('#')
            }.toMutableList()
            Regex("""#EXT-X-MAP:.*URI=\"([^\"]+)\"""").find(playlist)?.groupValues?.get(1)?.let {
                references.add(0, it)
            }
            val uniqueReferences = references.distinct()
            if (uniqueReferences.isEmpty()) error("HLS playlist has no fragments")
            val localNames = linkedMapOf<String, String>()
            uniqueReferences.forEachIndexed { index, remote ->
                coroutineContext.ensureActive()
                val target = base.resolve(remote)?.toString() ?: error("Invalid HLS fragment")
                val local = "segment-${index.toString().padStart(5, '0')}.m4s"
                val segment = File(root, local)
                if (!segment.isFile || segment.length() <= 0L) {
                    val temporary = File(root, "$local.part")
                    temporary.delete()
                    try {
                        Http.client.newCall(request(target)).execute().use { response ->
                            if (response.code == 408 || response.code == 425 || response.code == 429 || response.code >= 500) {
                                throw IOException("Temporary HLS fragment response (HTTP ${response.code})")
                            }
                            if (!response.isSuccessful) error("HLS fragment failed (HTTP ${response.code})")
                            val body = response.body ?: error("Empty HLS fragment")
                            val expected = body.contentLength().takeIf { it > 0L }
                            val copied = body.byteStream().use { input ->
                                temporary.outputStream().use { output -> input.copyTo(output) }
                            }
                            if (copied <= 0L || (expected != null && copied < expected)) {
                                error("HLS fragment was interrupted")
                            }
                        }
                        if (!temporary.renameTo(segment)) error("Could not checkpoint HLS fragment")
                    } catch (failure: Throwable) {
                        temporary.delete()
                        throw failure
                    }
                }
                localNames[remote] = local
                onProgress((index + 1).toLong(), uniqueReferences.size.toLong())
            }
            val localPlaylist = playlist
                .replace(Regex("""(URI=\")([^\"]+)(\")""")) { match ->
                    match.groupValues[1] + (localNames[match.groupValues[2]] ?: match.groupValues[2]) + match.groupValues[3]
                }
                .lineSequence().joinToString("\n") { line -> localNames[line.trim()] ?: line }
            File(root, "playlist.m3u8").writeText(localPlaylist)
            lyrics?.let { File(root, "lyrics.lrc").writeText(it.enhanced ?: it.plain.orEmpty()) }
            artwork?.let { File(root, "cover.${if (it.mime.contains("png")) "png" else "jpg"}").writeBytes(it.bytes) }
            Uri.fromFile(File(root, "playlist.m3u8"))
        } catch (e: Throwable) {
            // Keep verified complete segments. Only the in-flight segment is
            // discarded; the next attempt revalidates the manifest fingerprint.
            root.listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach { it.delete() }
            throw e
        }
    }
}
