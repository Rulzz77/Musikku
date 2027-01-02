package com.music.bitchord.recognition

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

internal data class RecognizedTrack(
    val title: String,
    val artist: String,
    val album: String?,
    val genre: String?,
    val coverArtUrl: String?,
    val shazamUrl: String?,
)

internal fun recognitionSearchQuery(title: String, artist: String): String =
    listOf(title, artist)
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .joinToString(" ")

internal object MusicRecognitionClient {
    private const val TARGET_SAMPLE_RATE = 16_000
    private const val MAX_RECORDING_DURATION_MS = 10_000L
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MIN_REQUEST_INTERVAL_MS = 1_200L
    private val recognitionCheckpointsMs = longArrayOf(2_200L, 3_800L, 5_500L, 7_500L, 10_000L)
    private val requestMutex = Mutex()

    @Volatile
    private var lastRequestStartedAtMs = 0L

    /**
     * Captures once and asks Shazam progressively. The first lookup starts after 2.2 s;
     * later checkpoints are attempted only after the previous request has returned no match.
     * PCM stays in memory and is converted to fingerprints on-device.
     */
    suspend fun recognize(
        context: Context,
        onMatchingStarted: suspend () -> Unit = {},
    ): RecognizedTrack? = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Microphone permission is not granted.")
        }
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) {
            throw IOException("This device does not have a microphone.")
        }

        val audioRecord = createRecorder() ?: throw IOException("The microphone could not be started.")
        supervisorScope {
            val buffer = ByteArray(8_192)
            val output = ByteArrayOutputStream(TARGET_SAMPLE_RATE * 2 * 10)
            val fingerprintSession = ShazamSignatureGenerator.Session()
            var fingerprintedBytes = 0
            var checkpointIndex = 0
            var pendingRequest: kotlinx.coroutines.Deferred<RecognizedTrack?>? = null
            var recognized: RecognizedTrack? = null

            try {
                audioRecord.startRecording()
                while (checkpointIndex < recognitionCheckpointsMs.size) {
                    currentCoroutineContext().ensureActive()
                    val read = audioRecord.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    when {
                        read > 0 -> output.write(buffer, 0, read)
                        read == 0 -> continue
                        else -> throw IOException("The microphone stopped while recording (audio error $read).")
                    }

                    val completedRequest = pendingRequest?.takeIf { it.isCompleted }
                    if (completedRequest != null) {
                        val match = completedRequest.await()
                        pendingRequest = null
                        if (match != null) {
                            recognized = match
                            break
                        }
                    }

                    val completePcmBytes = output.size() - (output.size() % 2)
                    val capturedDurationMs = (completePcmBytes / 2) * 1_000L / audioRecord.sampleRate

                    while (
                        checkpointIndex < recognitionCheckpointsMs.size &&
                        capturedDurationMs >= recognitionCheckpointsMs[checkpointIndex]
                    ) {
                        checkpointIndex++
                        // Do not stack requests. If Shazam is still working, the next
                        // checkpoint is skipped and the following one gets a fresh chance.
                        if (pendingRequest != null) continue
                        val rawPcm = output.toByteArray().let { bytes ->
                            if (bytes.size % 2 == 0) bytes else bytes.copyOf(bytes.size - 1)
                        }
                        if (!containsAudibleSignal(rawPcm)) continue

                        val pcm16k = if (audioRecord.sampleRate == TARGET_SAMPLE_RATE) {
                            rawPcm
                        } else {
                            resamplePcm16(rawPcm, audioRecord.sampleRate, TARGET_SAMPLE_RATE)
                        }
                        if (pcm16k.size <= fingerprintedBytes) continue

                        val newSamples = pcm16k.copyOfRange(fingerprintedBytes, pcm16k.size)
                        fingerprintSession.feedI16(newSamples)
                        fingerprintedBytes = pcm16k.size
                        val durationMs = fingerprintSession.sampleDurationMs
                        if (durationMs < 2_000L) continue

                        val signature = fingerprintSession.encodeSignature()
                        pendingRequest = async(Dispatchers.IO) {
                            requestShazam(signature, durationMs)
                        }
                        withContext(Dispatchers.Main.immediate) {
                            onMatchingStarted()
                        }
                    }

                    if (capturedDurationMs >= MAX_RECORDING_DURATION_MS) break
                }

                if (recognized == null) {
                    recognized = pendingRequest?.await()
                }
                if (recognized == null && !containsAudibleSignal(output.toByteArray())) {
                    throw IOException("No clear sound was captured. Move closer to the music and try again.")
                }
                recognized
            } finally {
                runCatching { audioRecord.stop() }
                audioRecord.release()
            }
        }
    }

    private fun createRecorder(): AudioRecord? {
        val rates = intArrayOf(TARGET_SAMPLE_RATE, 44_100, 48_000)
        val sources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
        } else {
            intArrayOf(MediaRecorder.AudioSource.MIC)
        }
        for (rate in rates) {
            val minimum = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimum <= 0) continue
            for (source in sources) {
                val candidate = runCatching {
                    AudioRecord(
                        source,
                        rate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minimum, 8_192),
                    )
                }.getOrNull() ?: continue
                if (candidate.state == AudioRecord.STATE_INITIALIZED) return candidate
                candidate.release()
            }
        }
        return null
    }

    internal fun resamplePcm16(input: ByteArray, inputRate: Int, outputRate: Int): ByteArray {
        require(input.size >= 2 && input.size % 2 == 0) { "PCM16 input must contain complete samples." }
        require(inputRate > 0 && outputRate > 0) { "Sample rates must be positive." }
        if (inputRate == outputRate) return input.copyOf()

        val source = ShortArray(input.size / 2) { index ->
            val offset = index * 2
            ((input[offset].toInt() and 0xff) or (input[offset + 1].toInt() shl 8)).toShort()
        }
        val ratio = outputRate.toDouble() / inputRate.toDouble()
        val outputCount = (source.size * ratio).toInt().coerceAtLeast(1)
        val output = ByteArray(outputCount * 2)
        for (index in 0 until outputCount) {
            val position = index / ratio
            val lower = position.toInt().coerceIn(0, source.lastIndex)
            val upper = (lower + 1).coerceAtMost(source.lastIndex)
            val fraction = position - lower
            val value = (source[lower] * (1.0 - fraction) + source[upper] * fraction).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output[index * 2] = (value and 0xff).toByte()
            output[index * 2 + 1] = ((value ushr 8) and 0xff).toByte()
        }
        return output
    }

    internal fun parseResult(body: String): RecognizedTrack? = runCatching {
        val root = JSONObject(body)
        val track = root.optJSONObject("track") ?: return null
        val title = track.optString("title").takeIf(String::isNotBlank) ?: return null
        val artist = track.optString("subtitle")
        val images = track.optJSONObject("images")
        val genres = track.optJSONObject("genres")
        RecognizedTrack(
            title = title,
            artist = artist,
            album = track.metadataValue("Album"),
            genre = genres?.optString("primary")?.takeIf(String::isNotBlank),
            coverArtUrl = safeHttpUrl(
                images?.optString("coverarthq")?.takeIf(String::isNotBlank)
                    ?: images?.optString("coverart")?.takeIf(String::isNotBlank),
            ),
            shazamUrl = safeHttpUrl(track.optString("url").takeIf(String::isNotBlank)),
        )
    }.getOrNull()

    private suspend fun requestShazam(signature: String, sampleDurationMs: Long): RecognizedTrack? =
        requestMutex.withLock {
            val waitMs = MIN_REQUEST_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastRequestStartedAtMs)
            if (lastRequestStartedAtMs != 0L && waitMs > 0) delay(waitMs)
            lastRequestStartedAtMs = SystemClock.elapsedRealtime()
            requestShazamBlocking(signature, sampleDurationMs)
        }

    private fun requestShazamBlocking(signature: String, sampleDurationMs: Long): RecognizedTrack? {
        val timestamp = System.currentTimeMillis() / 1_000L
        val signatureInfo = JSONObject()
            .put("samplems", sampleDurationMs)
            .put("timestamp", timestamp)
            .put("uri", signature)
        val placeholderLocation = JSONObject()
            .put("altitude", 300.0)
            .put("latitude", 45.0)
            .put("longitude", 2.0)
        val payload = JSONObject()
            .put("geolocation", placeholderLocation)
            .put("signature", signatureInfo)
            .put("timestamp", timestamp)
            .put("timezone", TimeZone.getDefault().id)
            .toString()
        val first = UUID.randomUUID().toString().uppercase(Locale.ROOT)
        val second = UUID.randomUUID().toString()
        val endpoint = URL(
            "https://amp.shazam.com/discovery/v5/en/ID/android/-/tag/$first/$second" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3",
        )
        val connection = endpoint.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14)")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Language", "en_ID")
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.outputStream.use { stream ->
                stream.write(payload.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            if (responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (responseCode == 429) throw IOException("429: Shazam is temporarily rate-limiting requests.")
            if (responseCode !in 200..299) {
                throw IOException("Shazam matching service returned HTTP $responseCode.")
            }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseResult(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun containsAudibleSignal(pcm: ByteArray): Boolean {
        var peak = 0
        var sumSquares = 0.0
        var samples = 0
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = ((pcm[index].toInt() and 0xff) or (pcm[index + 1].toInt() shl 8)).toShort().toInt()
            val magnitude = abs(sample)
            peak = maxOf(peak, magnitude)
            sumSquares += sample.toDouble() * sample.toDouble()
            samples++
            index += 2
        }
        if (samples == 0) return false
        val rms = sqrt(sumSquares / samples)
        return peak > 80 && rms > 24.0
    }

    private fun JSONObject.metadataValue(name: String): String? {
        val sections = optJSONArray("sections") ?: return null
        for (index in 0 until sections.length()) {
            val section = sections.optJSONObject(index) ?: continue
            if (section.optString("type") != "SONG") continue
            val metadata = section.optJSONArray("metadata") ?: continue
            for (metadataIndex in 0 until metadata.length()) {
                val item = metadata.optJSONObject(metadataIndex) ?: continue
                if (item.optString("title") == name) {
                    return item.optString("text").takeIf(String::isNotBlank)
                }
            }
        }
        return null
    }

    private fun safeHttpUrl(raw: String?): String? {
        val value = raw?.trim()?.takeIf(String::isNotBlank) ?: return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val safeScheme = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
        return value.takeIf { safeScheme && !uri.host.isNullOrBlank() }
    }
}
