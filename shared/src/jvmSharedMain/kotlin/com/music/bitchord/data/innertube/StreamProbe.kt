package com.music.bitchord.data.innertube

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Checks the same byte range and request headers that the real media fetch will use.
 *
 * This is intentionally synchronous: StreamResolver calls it from its IO resolver
 * path, and OkHttp's call timeout bounds both a slow response and a stalled body.
 * The client and request policy are injected so weak-network behaviour can be tested
 * against a local HTTP server without calling YouTube.
 */
internal class StreamProbe(
    private val client: OkHttpClient,
    private val rangeBytesFor: (String) -> Long,
    private val mediaHeadersFor: (String) -> Map<String, String>,
    private val authBoundaryBytes: Long = DEFAULT_AUTH_BOUNDARY_BYTES,
    private val bytesToRead: Long = DEFAULT_BYTES_TO_READ,
) {
    fun execute(url: String): StreamProbeResult {
        val length = url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()
        val start = if (length != null && length > authBoundaryBytes + bytesToRead) {
            authBoundaryBytes
        } else {
            0L
        }

        // Long.MAX_VALUE means the host does not cap ranges. Do not add it to
        // start: that can overflow and turn a valid request into a negative range.
        val window = rangeBytesFor(url)
        val range = when {
            window != Long.MAX_VALUE -> "bytes=$start-${minOf(start + window, length ?: Long.MAX_VALUE) - 1}"
            length != null -> "bytes=$start-${length - 1}"
            else -> "bytes=$start-"
        }

        val sentHeaders = mediaHeadersFor(url)
        val request = Request.Builder()
            .url(url)
            .header("Range", range)
            .apply { sentHeaders.forEach { (name, value) -> header(name, value) } }
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val contentType = response.header("Content-Type")
                val verdict = when {
                    response.code in REFUSAL_CODES -> StreamProbeVerdict.REFUSED
                    response.code !in 200..299 && response.code != 416 -> StreamProbeVerdict.UNREACHABLE
                    contentType?.startsWith("audio/") != true -> StreamProbeVerdict.REFUSED
                    response.body?.source()?.request(bytesToRead) != true -> StreamProbeVerdict.UNREACHABLE
                    else -> StreamProbeVerdict.OK
                }
                StreamProbeResult(
                    verdict = verdict,
                    responseCode = response.code,
                    contentType = contentType,
                    range = range,
                    sentHeaderNames = sentHeaders.keys,
                )
            }
        } catch (error: Exception) {
            StreamProbeResult(
                verdict = StreamProbeVerdict.UNREACHABLE,
                range = range,
                sentHeaderNames = sentHeaders.keys,
                failure = error,
            )
        }
    }

    private companion object {
        val REFUSAL_CODES = setOf(403, 404, 410)
        const val DEFAULT_AUTH_BOUNDARY_BYTES = 1024L * 1024
        const val DEFAULT_BYTES_TO_READ = 16L * 1024
    }
}

internal enum class StreamProbeVerdict {
    OK,
    REFUSED,
    UNREACHABLE,
}

internal data class StreamProbeResult(
    val verdict: StreamProbeVerdict,
    val responseCode: Int? = null,
    val contentType: String? = null,
    val range: String? = null,
    val sentHeaderNames: Set<String> = emptySet(),
    val failure: Exception? = null,
)
