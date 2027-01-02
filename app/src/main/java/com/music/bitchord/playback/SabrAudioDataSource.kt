package com.music.bitchord.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.metrolist.innertubex.sabr.SabrChunk
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.innertube.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InterruptedIOException
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Adapts InnerTubeX's segmented SABR audio flow to Media3's sequential DataSource contract.
 *
 * Media3 still sees one byte-addressable audio resource, so its cache and progressive extractor do
 * not need to know about UMP/SABR. Reopening at a byte position starts a fresh SABR flow near the
 * segment time previously observed for that byte range, then discards the prefix before the
 * requested offset. Direct HTTP playback continues to use ChunkedDataSource unchanged.
 */
@UnstableApi
internal class SabrAudioDataSource : BaseDataSource(true) {

    private var videoId: String? = null
    private var sessionId: String? = null
    private var indexKey: String? = null
    private var request: DataSpec? = null
    private var producerScope: CoroutineScope? = null
    private var producer: Job? = null
    private var chunks: Channel<SabrChunk>? = null
    private var currentBytes: ByteArray? = null
    private var currentOffset = 0
    private var readPosition = 0L
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var totalLength: Long? = null
    private var started = false
    private var failureReported = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.uri.scheme != "sabr") {
            throw IOException("SABR DataSource received a non-SABR URI")
        }

        val id = dataSpec.uri.host?.takeIf { it.isNotBlank() }
            ?: dataSpec.uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: throw IOException("SABR URI is missing its video id")

        val session = dataSpec.uri.getQueryParameter("session")
            ?: throw IOException("SABR URI is missing its playback session token")
        videoId = id
        sessionId = session
        indexKey = try {
            InnerTubeXResolver.sabrIndexKey(id, session)
        } catch (error: Exception) {
            forgetChoiceForSession(id, session)
            StreamResolver.onSabrPlaybackFailed(id, session)
            throw IOException("SABR playback session is no longer available", error)
        }
        request = dataSpec
        readPosition = dataSpec.position
        totalLength = try {
            InnerTubeXResolver.sabrContentLengthBytes(id, session)
        } catch (error: Exception) {
            forgetChoiceForSession(id, session)
            StreamResolver.onSabrPlaybackFailed(id, session)
            throw IOException("SABR playback session changed before opening", error)
        }
        val resourceLength = totalLength
        bytesRemaining = when {
            resourceLength != null && dataSpec.position >= resourceLength -> 0L
            dataSpec.length != C.LENGTH_UNSET.toLong() && resourceLength != null ->
                minOf(dataSpec.length, (resourceLength - dataSpec.position).coerceAtLeast(0L))
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            resourceLength != null -> (resourceLength - dataSpec.position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }

        if (bytesRemaining != 0L) {
            val startMs = SabrByteTimeIndex.startMs(requireNotNull(indexKey), dataSpec.position)
            val queue = Channel<SabrChunk>(capacity = 1)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            chunks = queue
            producerScope = scope
            producer = scope.launch {
                try {
                    InnerTubeXResolver.sabrAudioChunks(id, session, startMs).collect { chunk ->
                        queue.send(chunk)
                    }
                    queue.close()
                } catch (cancelled: CancellationException) {
                    queue.cancel(cancelled)
                    throw cancelled
                } catch (error: Throwable) {
                    queue.close(error)
                }
            }
        }

        transferStarted(dataSpec)
        started = true
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        while (true) {
            val activeBytes = currentBytes
            if (activeBytes != null && currentOffset < activeBytes.size) {
                val requested = minOf(length, activeBytes.size - currentOffset)
                val count = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
                    requested
                } else {
                    minOf(requested.toLong(), bytesRemaining).toInt()
                }
                if (count <= 0) return C.RESULT_END_OF_INPUT

                System.arraycopy(activeBytes, currentOffset, buffer, offset, count)
                currentOffset += count
                readPosition += count
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= count
                bytesTransferred(count)
                if (currentOffset >= activeBytes.size) {
                    currentBytes = null
                    currentOffset = 0
                }
                return count
            }

            val queue = chunks ?: return C.RESULT_END_OF_INPUT
            val received = try {
                runBlocking { queue.receiveCatching() }
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("SABR audio read was interrupted").apply {
                    initCause(interrupted)
                }
            } catch (cancelled: CancellationException) {
                throw InterruptedIOException("SABR audio read was cancelled").apply {
                    initCause(cancelled)
                }
            }

            received.exceptionOrNull()?.let { error ->
                if (error is CancellationException) {
                    throw InterruptedIOException("SABR audio read was cancelled").apply { initCause(error) }
                }
                throw sabrFailure(error)
            }
            val chunk = received.getOrNull()
            if (chunk == null) {
                if (bytesRemaining > 0L ||
                    (bytesRemaining == C.LENGTH_UNSET.toLong() && totalLength?.let { readPosition < it } == true)
                ) {
                    throw sabrFailure(IOException("SABR audio stream ended before the requested byte range was complete"))
                }
                return C.RESULT_END_OF_INPUT
            }

            if (!chunk.isInitialization && chunk.startMs != null) {
                SabrByteTimeIndex.record(id = requireNotNull(indexKey), chunk = chunk)
            }

            val chunkEnd = chunk.endRangeExclusive
            if (chunkEnd <= readPosition) continue
            if (chunk.startRange > readPosition) {
                throw sabrFailure(
                    IOException("SABR audio byte-range gap at $readPosition (next segment starts at ${chunk.startRange})"),
                )
            }

            val skip = (readPosition - chunk.startRange).coerceAtLeast(0L)
            if (skip >= chunk.data.size.toLong()) continue
            currentBytes = chunk.data
            currentOffset = skip.toInt()
        }
    }

    private fun forgetChoiceForSession(id: String, failedSessionId: String) {
        val current = StreamChoice.of(id)?.url ?: return
        if (current.startsWith("sabr://") &&
            Uri.parse(current).getQueryParameter("session") == failedSessionId
        ) {
            StreamChoice.forget(id)
        }
    }

    private fun sabrFailure(error: Throwable): IOException {
        val id = videoId
        if (error !is CancellationException && error !is InterruptedIOException && id != null && !failureReported) {
            failureReported = true
            indexKey?.let(SabrByteTimeIndex::clear)
            sessionId?.let { forgetChoiceForSession(id, it) }
            sessionId?.let { StreamResolver.onSabrPlaybackFailed(id, it) }
            TrackLog.w("MusikKu", "SABR audio failed for $id; requesting a direct-stream fallback", error, about = id)
        }
        return error as? IOException ?: IOException("SABR audio transport failed", error)
    }

    override fun getUri(): Uri? = request?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        producer?.cancel()
        producer = null
        producerScope?.cancel()
        producerScope = null
        chunks?.cancel()
        chunks = null
        currentBytes = null
        currentOffset = 0
        request = null
        videoId = null
        sessionId = null
        indexKey = null
        bytesRemaining = C.LENGTH_UNSET.toLong()
        totalLength = null
        failureReported = false
        if (started) {
            started = false
            transferEnded()
        }
    }
}

/**
 * Remembers the SABR segment time at each observed byte offset. Media3 asks for byte ranges on seek;
 * the index lets the next SABR collection begin close to that range instead of downloading from 0.
 * Both track count and per-track entries are bounded for long-running playback sessions.
 */
internal object SabrByteTimeIndex {
    private const val MAX_TRACKS = 48
    private const val MAX_SEGMENTS_PER_TRACK = 768

    private val lock = Any()
    private val indexes = LinkedHashMap<String, ConcurrentSkipListMap<Long, Long>>(16, 0.75f, true)

    fun startMs(id: String, bytePosition: Long): Long = synchronized(lock) {
        indexes[id]?.floorEntry(bytePosition)?.value ?: 0L
    }

    fun record(id: String, chunk: SabrChunk) {
        val startMs = chunk.startMs ?: return
        synchronized(lock) {
            val index = indexes.getOrPut(id) { ConcurrentSkipListMap() }
            index[chunk.startRange] = startMs
            while (index.size > MAX_SEGMENTS_PER_TRACK) {
                index.pollFirstEntry()
            }
            while (indexes.size > MAX_TRACKS) {
                val oldest = indexes.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                } else {
                    break
                }
            }
        }
    }

    fun clear(id: String) = synchronized(lock) {
        indexes.remove(id)
        Unit
    }
}

/**
 * Routes only the synthetic SABR scheme to [SabrAudioDataSource]. Every ordinary HTTP, HLS,
 * local and SMB source retains the existing DataSource chain.
 */
@UnstableApi
internal class SabrRoutingDataSource private constructor(
    private val directFactory: DataSource.Factory,
    private val sabrFactory: DataSource.Factory,
) : DataSource {

    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme == "sabr") {
            sabrFactory.createDataSource()
        } else {
            directFactory.createDataSource()
        }
        delegate = source
        listeners.forEach(source::addTransferListener)
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        delegate?.close()
        delegate = null
    }

    class Factory(
        private val directFactory: DataSource.Factory,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            SabrRoutingDataSource(
                directFactory = directFactory,
                sabrFactory = DataSource.Factory { SabrAudioDataSource() },
            )
    }
}
