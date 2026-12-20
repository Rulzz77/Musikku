package com.music.bitchord.download

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pulls a resolved stream onto disk.
 *
 * Two things here are not obvious and both are load-bearing:
 *
 *  - **Bounded ranges, not one long GET.** googlevideo paces a continuous
 *    response down to roughly playback speed — about 15kB/s, against 5.7MB/s
 *    for the same bytes asked for as ranges. That is the difference between a
 *    four-minute track saving in a second and saving in four minutes, and it is
 *    the same finding [ChunkedDataSource][com.music.bitchord.playback.ChunkedDataSource]
 *    exists for.
 *  - **The client's own headers.** googlevideo bakes the identity that minted a
 *    URL into it as `c=`/`cver=` and compares that against the headers of the
 *    request that comes back for the bytes. Fetching with anything else is a
 *    403 — so the fetch is dressed as whatever the URL says made it, which
 *    [PlayerClient.forStreamUrl] can recover from the URL alone.
 *
 * Sequential rather than parallel. Ranges are served at line rate, and a
 * typical AAC track is four megabytes: splitting that across connections buys
 * nothing a user could perceive and costs the temp files and reassembly that a
 * cancelled download would then have to clean up.
 *
 * None of the above is true of a stream from a configured source rather than
 * from YouTube, which is what [fetchDirect] is for.
 */
internal class ResumeRejectedException(message: String) : Exception(message)

object Downloader {

    private const val TAG = "BitChord"

    /**
     * A stable identity for the selected YouTube rendition. Signed URL query
     * parameters are intentionally excluded: they expire, while itag/container
     * identify the media representation whose bytes are safe to concatenate.
     */
    fun resumeIdentity(stream: StreamResolver.Stream): String? {
        val url = stream.url.toHttpUrlOrNull() ?: return null
        val itag = url.queryParameter("itag") ?: return null
        return "youtube:$itag:${stream.downloadExtension}:${stream.mimeType}"
    }

    /** Matches the range size read-ahead settled on; large enough to amortise, small enough to cancel promptly. */
    private const val CHUNK_BYTES = 2L * 1024 * 1024

    private const val BUFFER_BYTES = 64 * 1024

    /**
     * Fetch all of [stream] into [sink].
     *
     * @param maxKbps the ceiling [stream] was resolved under, needed again for
     *   the re-resolve below. Resolving at a different one would pick a
     *   different rung of the selected audio ladder, and the length check that guards the
     *   resume would then fail a retry that had nothing wrong with it.
     * @param requireM4a whether a re-resolve must remain AAC-in-MP4 for an
     *   exported Music-folder destination.
     * @param onProgress called as bytes land, with the running total and the
     *   full size. Never called with a total of zero.
     * @return how many bytes were written.
     */
    suspend fun fetch(
        videoId: String,
        stream: StreamResolver.Stream,
        maxKbps: Int,
        requireM4a: Boolean,
        sink: OutputStream,
        onProgress: (written: Long, total: Long) -> Unit,
        startPosition: Long = 0L,
        expectedTotal: Long? = null,
        onTotalKnown: (Long) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        var url = stream.url
        val total = contentLength(url) ?: error("Track unavailable: no length to fetch")
        if (expectedTotal != null && expectedTotal != total) {
            throw ResumeRejectedException("The selected audio stream changed; restarting safely")
        }
        if (startPosition < 0L || startPosition > total) {
            throw ResumeRejectedException("The saved download position is invalid")
        }
        onTotalKnown(total)

        var position = startPosition
        var reresolved = false
        val buffer = ByteArray(BUFFER_BYTES)

        while (position < total) {
            coroutineContext.ensureActive()
            val length = minOf(CHUNK_BYTES, PlayerClient.rangeBytesFor(url), total - position)

            val response = try {
                open(url, position, length)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "range at $position failed for $videoId: ${e.message}")
                throw e
            }

            // A URL that served its opening and then refuses is the one failure
            // worth a second attempt: it means the identity behind it has been
            // stood down mid-download, not that the track is gone. Telling the
            // resolver is what stops the next track failing the same way.
            if (response.code in REFUSAL_CODES) {
                response.close()
                StreamResolver.onPlaybackRefused(url, response.code)
                if (reresolved) error("Download refused after ${position}B (HTTP ${response.code})")
                reresolved = true
                Log.w(TAG, "re-resolving $videoId after HTTP ${response.code} at $position")
                val previousItag = url.toHttpUrlOrNull()?.queryParameter("itag")
                url = StreamResolver.resolveForDownload(videoId, maxKbps, requireM4a).url
                val refreshedItag = url.toHttpUrlOrNull()?.queryParameter("itag")
                if (position > 0L && previousItag != null && refreshedItag != previousItag) {
                    throw ResumeRejectedException("The refreshed stream uses a different audio format")
                }
                // Resolving again re-runs the whole client walk, and a
                // different client can answer with a different format. Resuming
                // one stream into the middle of another produces a file that is
                // the right length and unplayable, so a length that has moved
                // is a failure rather than something to work around.
                if (contentLength(url) != total) {
                    if (position > 0L) throw ResumeRejectedException("The refreshed stream has a different length")
                    error("The stream changed mid-download — try again")
                }
                continue
            }

            if (response.code == 408 || response.code == 425 || response.code == 429 || response.code >= 500) {
                val code = response.code
                response.close()
                throw IOException("Temporary download server response (HTTP $code)")
            }
            if (response.code == 200 && position == 0L) {
                // Some compatible hosts ignore Range on the first request.
                // A whole-file response is safe only from byte zero.
                response.use {
                    val body = it.body ?: error("Download failed: empty response")
                    val source = body.byteStream()
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = source.read(buffer)
                        if (read == -1) break
                        sink.write(buffer, 0, read)
                        position += read
                        onProgress(position, total)
                    }
                }
                sink.flush()
                (sink as? java.io.FileOutputStream)?.fd?.sync()
                if (position != total) error("Download ended at ${position}B of $total")
                return@withContext position
            }
            if (response.code != 206) {
                val code = response.code
                response.close()
                if (position > 0L) throw ResumeRejectedException("This server no longer accepts byte-range resume (HTTP $code)")
                error("Download failed (HTTP $code)")
            }

            response.use {
                val contentRange = it.header("Content-Range")
                val range = contentRange?.let {
                    Regex("""bytes\s+(\d+)-(\d+)/(\d+)""").matchEntire(it.trim())
                }
                val rangeStart = range?.groupValues?.get(1)?.toLongOrNull()
                val rangeTotal = range?.groupValues?.get(3)?.toLongOrNull()
                if (rangeStart != position || rangeTotal != total) {
                    throw ResumeRejectedException("The server returned a different byte range")
                }
                val body = it.body ?: error("Download failed: empty response")
                val source = body.byteStream()
                var readForChunk = 0L
                while (readForChunk < length) {
                    coroutineContext.ensureActive()
                    val wanted = minOf(buffer.size.toLong(), length - readForChunk).toInt()
                    val read = source.read(buffer, 0, wanted)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    readForChunk += read
                    position += read
                    onProgress(position, total)
                }
                // A range that stops short is not fatal on its own — the next
                // pass simply asks for what is left — but one that yields
                // nothing at all would loop here forever.
                if (readForChunk == 0L) error("Download stalled at ${position}B")
                sink.flush()
                (sink as? java.io.FileOutputStream)?.fd?.sync()
            }
        }

        sink.flush()
        (sink as? java.io.FileOutputStream)?.fd?.sync()
        position
    }

    /**
     * Fetch all of [url] into [sink], for a stream that isn't googlevideo's.
     *
     * Used for sources that did not prove a stable resume contract. It makes
     * one GET rather than inferring a checkpoint from an expiring URL. A source
     * with a strong ETag and a successful range probe uses
     * [fetchDirectResumable] instead; manifests retain their own segment path.
     *  - **The source's own headers.** A source hands them over alongside the
     *    URL — see [SourceStream.headers][com.music.bitchord.data.sources.SourceStream.headers]
     *    — and they are whatever that server binds its links to. The
     *    [PlayerClient] identity [fetch] recovers from a googlevideo URL means
     *    nothing here.
     *
     * There is no re-resolve on a refusal either. [fetch] has one because a
     * googlevideo URL is minted against a session that can be stood down
     * mid-download; a source's URL that stops working has a server behind it
     * with its own reasons, and the caller falling back to YouTube is a better
     * answer than asking again.
     *
     * @param onProgress called as bytes land, and only when the response stated
     *   a length to measure against — an unstated one leaves the progress
     *   indeterminate rather than dividing by zero.
     * @return how many bytes were written.
     */
    suspend fun fetchDirect(
        url: String,
        headers: Map<String, String>,
        sink: OutputStream,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()

        Http.client.newCall(request).execute().use { response ->
            if (response.code == 408 || response.code == 425 || response.code == 429 || response.code >= 500) {
                throw IOException("Temporary download server response (HTTP ${response.code})")
            }
            if (response.code !in 200..299) error("Download failed (HTTP ${response.code})")
            val body = response.body ?: error("Download failed: empty response")
            val total = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
            val source = body.byteStream()
            val buffer = ByteArray(BUFFER_BYTES)
            var written = 0L

            while (true) {
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
                written += read
                if (total != null) onProgress(written, total)
            }
            sink.flush()

            // A stated length that didn't all arrive is the one failure the
            // pending-row dance cannot catch on its own: nothing threw, so
            // committing would publish a file that looks whole and stops
            // halfway through the song.
            if (total != null && written < total) {
                error("Download stopped at ${written}B of $total — try again")
            }
            if (written == 0L) error("Download failed: nothing was sent")
            Log.d(TAG, "fetched ${written}B directly")
            written
        }
    }
 

    /**
     * Resume a direct source only when its probe supplied a strong ETag and
     * demonstrated byte-range support. Every response must carry the same ETag
     * and exact range; otherwise the caller discards the checkpoint and starts
     * this track again rather than splicing two different files together.
     */
    internal suspend fun fetchDirectResumable(
        url: String,
        headers: Map<String, String>,
        sink: OutputStream,
        resumeValidator: String,
        startPosition: Long,
        expectedTotal: Long?,
        onProgress: (written: Long, total: Long) -> Unit,
        onTotalKnown: (Long) -> Unit,
        onResumeValidatorChanged: (validator: String, total: Long) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        require(strongEtag(resumeValidator) == resumeValidator) {
            "A strong ETag is required to resume this source"
        }
        if (startPosition < 0L || (expectedTotal != null && startPosition > expectedTotal)) {
            throw ResumeRejectedException("The saved source download position is invalid")
        }

        var position = startPosition
        var total = expectedTotal
        var activeValidator = resumeValidator
        val buffer = ByteArray(BUFFER_BYTES)

        while (total == null || position < total) {
            coroutineContext.ensureActive()
            val request = Request.Builder()
                .url(url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Range", "bytes=$position-")
                    header("If-Range", activeValidator)
                }
                .build()

            Http.client.newCall(request).execute().use { response ->
                val status = response.code
                if (status == 408 || status == 425 || status == 429 || status >= 500) {
                    throw IOException("Temporary download server response (HTTP $status)")
                }
                if (status == 412 || status == 416 || (position > 0L && status == 200)) {
                    throw ResumeRejectedException("The source no longer accepts the saved byte range")
                }
                if (status != 200 && status != 206) {
                    throw IOException("Download failed (HTTP $status)")
                }
                val responseValidator = strongEtag(response.header("ETag"))
                val validatorChanged = responseValidator != activeValidator
                if (validatorChanged) {
                    // A changed representation is never appended to old bytes.
                    // At byte zero it is safe to adopt the new strong validator;
                    // a resumed request must restart before accepting it.
                    if (position != 0L || responseValidator == null) {
                        throw ResumeRejectedException("The source file changed since the checkpoint was saved")
                    }
                    activeValidator = responseValidator
                }

                val responseTotal: Long
                val chunkBytes: Long
                if (status == 206) {
                    val range = parseContentRange(response.header("Content-Range"))
                        ?: throw ResumeRejectedException("The source returned an invalid byte range")
                    if (range.start != position || range.endInclusive < range.start) {
                        throw ResumeRejectedException("The source returned a different byte range")
                    }
                    responseTotal = range.total
                    chunkBytes = range.endInclusive - range.start + 1L
                    if (chunkBytes <= 0L) {
                        throw ResumeRejectedException("The source returned an empty byte range")
                    }
                } else {
                    // A server may stop supporting Range after the probe. A
                    // whole-file response is safe only when no bytes exist yet.
                    if (position != 0L) {
                        throw ResumeRejectedException("The source stopped honouring byte ranges")
                    }
                    responseTotal = response.header("Content-Length")?.toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?: throw IOException("Source did not report its complete file size")
                    chunkBytes = responseTotal
                }

                if (total != null && total != responseTotal) {
                    throw ResumeRejectedException("The source file size changed during download")
                }
                total = responseTotal
                if (validatorChanged) onResumeValidatorChanged(activeValidator, responseTotal)
                onTotalKnown(responseTotal)

                val body = response.body ?: throw IOException("Download failed: empty response")
                val source = body.byteStream()
                var remaining = chunkBytes
                while (remaining > 0L) {
                    coroutineContext.ensureActive()
                    val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = source.read(buffer, 0, wanted)
                    if (read == -1) throw IOException("Source download stopped at ${position}B of $responseTotal")
                    sink.write(buffer, 0, read)
                    position += read
                    remaining -= read
                    onProgress(position, responseTotal)
                }
                sink.flush()
                (sink as? java.io.FileOutputStream)?.fd?.sync()
            }
        }

        if (position != total) throw IOException("Source download ended at ${position}B of $total")
        position
    }

    internal data class ContentByteRange(
        val start: Long,
        val endInclusive: Long,
        val total: Long,
    )

    internal fun parseContentRange(value: String?): ContentByteRange? {
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
            .matchEntire(value?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (total <= 0L || start > end || end >= total) return null
        return ContentByteRange(start, end, total)
    }

    internal fun strongEtag(value: String?): String? {
        val etag = value?.trim()?.takeIf { it.length >= 2 } ?: return null
        if (etag.startsWith("W/", ignoreCase = true)) return null
        if (etag.first() != '"' || etag.last() != '"') return null
        return etag
    }

    /**
     * A container a source's file can be kept in, named for what its opening
     * bytes say rather than for what the source called it.
     *
     * The bytes are the only witness worth believing here. Sources label
     * loosely — `aac` for both raw ADTS and AAC-in-MP4, `flac` on an HLS
     * playlist, nothing at all on an extensionless URL — and a download has to
     * name the file before it is written. Filed under the wrong extension, a
     * file either won't open or opens as the wrong thing.
     *
     * AIFF is deliberately absent: the player has no extractor for it, so a
     * saved AIFF would be a download that can never be played back here.
     *
     * @param codec the codec this container settles on its own, or null when
     *   it can carry several and only the source's own word can say which.
     */
    internal enum class Container(val extension: String, val mimeType: String, val codec: String?) {
        FLAC("flac", "audio/flac", "flac"),
        WAV("wav", "audio/x-wav", "wav"),
        MP4("m4a", "audio/mp4", null),
        MP3("mp3", "audio/mpeg", "mp3"),
        ADTS("aac", "audio/aac", "aac"),
        OGG("ogg", "audio/ogg", null),
        WEBM("webm", "audio/webm", null),
    }

    /** What [probe] found at the end of a source's URL. */
    internal sealed interface Probe {
        /** Audio, in [container], [totalBytes] long when the server said. */
        data class File(
            val container: Container,
            val totalBytes: Long?,
            /** Strong HTTP validator, present only when the probe proved byte-range support. */
            val resumeValidator: String? = null,
        ) : Probe

        /** An index of the audio rather than the audio — HLS, or DASH when [dash]. */
        data class Manifest(val dash: Boolean) : Probe
    }

    /**
     * Read the opening of a source URL and say what is there, or null when it
     * is nothing a download can keep.
     *
     * Called on every candidate before it is allowed to win, not only on the
     * winner. Some backends label an HLS playlist as FLAC (the reference addon
     * serves one from an extensionless `/dash/{id}`), and fetched as a file
     * that is a tiny `.flac` no player can open, reported as a success. A
     * candidate that cannot be kept also must not win only to be thrown away,
     * because that sends the download to YouTube past a copy that could have
     * been kept.
     *
     * @param statedCodec what the source called it, which only breaks the tie
     *   for an ID3-prefixed file. The bytes decide everything else.
     */
    internal suspend fun probe(
        url: String,
        headers: Map<String, String>,
        statedCodec: String? = null,
    ): Probe? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url)
                .header("Range", "bytes=0-${PROBE_BYTES - 1}")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            // Awaited rather than executed: this runs inside the download
            // lookup's race, which has a deadline to keep, and a blocking call
            // would hold that race open past it on a server that stalled.
            Http.client.newCall(request).awaitResponse().use { response ->
                if (response.code !in 200..299) {
                    Log.w(TAG, "probe refused (HTTP ${response.code})")
                    return@use null
                }
                // A 206 states the whole length after the slash; a 200 is a
                // server that ignored the range and is sending all of it.
                val total = if (response.code == 206) {
                    response.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull()
                } else {
                    response.header("Content-Length")?.toLongOrNull()
                }?.takeIf { it > 0 }
                val source = response.body?.source() ?: return@use null
                source.request(PROBE_BYTES.toLong())
                val head = source.buffer.readByteArray(minOf(source.buffer.size, PROBE_BYTES.toLong()))
                val resumeValidator = if (
                    response.code == 206 &&
                    parseContentRange(response.header("Content-Range"))?.start == 0L &&
                    total != null
                ) {
                    strongEtag(response.header("ETag"))
                } else {
                    null
                }
                sniff(head, response.header("Content-Type").orEmpty(), statedCodec, total, resumeValidator)
            }
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "could not probe source file: ${it.message}")
        }.getOrNull()
    }

    /** [Call.execute], but given up on — and the call cancelled — when the coroutine is. */
    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    /** [probe]'s judgement, apart from the request so it can be tested on bytes alone. */
    internal fun sniff(
        head: ByteArray,
        contentType: String,
        statedCodec: String?,
        totalBytes: Long?,
        resumeValidator: String? = null,
    ): Probe? {
        val type = contentType.lowercase()
        // Read byte for byte, so a UTF-8 byte-order mark arrives as its three
        // Latin-1 characters rather than as one.
        val text = String(head, Charsets.ISO_8859_1).removePrefix("ï»¿").trimStart()
        if ("mpegurl" in type || text.startsWith("#EXTM3U")) return Probe.Manifest(dash = false)
        if ("dash+xml" in type || "<MPD" in text) return Probe.Manifest(dash = true)
        return containerOf(head, statedCodec)?.let { Probe.File(it, totalBytes, resumeValidator) }
    }

    private fun containerOf(head: ByteArray, statedCodec: String?): Container? {
        fun at(offset: Int, ascii: String) = head.size >= offset + ascii.length &&
            ascii.indices.all { head[offset + it] == ascii[it].code.toByte() }
        return when {
            at(0, "fLaC") -> Container.FLAC
            at(0, "RIFF") && at(8, "WAVE") -> Container.WAV
            at(4, "ftyp") -> Container.MP4
            at(0, "OggS") -> Container.OGG
            head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> Container.WEBM
            // An ID3 tag can run to megabytes of artwork, so what follows it is
            // usually out of reach. MP3 is what nearly always sits behind one;
            // a source that said AAC gets the benefit of the doubt.
            at(0, "ID3") -> if (statedCodec.equals("aac", ignoreCase = true)) Container.ADTS else Container.MP3
            head.size >= 2 && head[0] == 0xFF.toByte() -> {
                val second = head[1].toInt() and 0xFF
                when {
                    // ADTS: twelve sync bits, then layer bits that are always zero.
                    second and 0xF6 == 0xF0 -> Container.ADTS
                    // MPEG audio: eleven sync bits and a layer that isn't the reserved zero.
                    second and 0xE0 == 0xE0 && second and 0x06 != 0 -> Container.MP3
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Enough to see past an XML prolog to an `<MPD`, and far more than any magic number needs. */
    private const val PROBE_BYTES = 512

    private fun open(url: String, position: Long, length: Long) = Http.client
        .newCall(
            Request.Builder()
                .url(url)
                .header("Range", "bytes=$position-${position + length - 1}")
                .apply {
                    StreamResolver.mediaHeadersFor(url)
                        .forEach { (name, value) -> header(name, value) }
                }
                .build(),
        )
        .execute()

    /**
     * How many bytes the whole track is.
     *
     * Every progressive googlevideo URL carries it as `clen`, which costs no
     * request at all. The `bytes=0-0` probe behind it is for the URLs that
     * don't — the extraction failsafe can produce one — and reads the total out
     * of the `Content-Range` header of a one-byte response.
     */
    private fun contentLength(url: String): Long? {
        url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?.let { return it }

        return runCatching {
            open(url, 0, 1).use { response ->
                response.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.toLongOrNull()
                    ?.takeIf { it > 0 }
            }
        }.onFailure { Log.w(TAG, "could not measure the track: ${it.message}") }.getOrNull()
    }

    private val REFUSAL_CODES = setOf(403, 404, 410)
}
