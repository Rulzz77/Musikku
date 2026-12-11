package com.music.bitchord.data.lyrics

import android.content.Context
import com.music.bitchord.data.Http
import com.music.bitchord.data.listentogether.ListenTogether
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Cross-device Community TTML transport.
 *
 * The server accepts immutable first contributions only. This client never
 * writes a server response into the user's local-import directory; downloaded
 * community lyrics live in their own cache so an existing local import wins.
 */
internal object CommunityTtmlLyricsApi {
    private const val MAX_RESPONSE_BYTES = CommunityTtmlLyricsStore.MAX_TTML_BYTES * 6 + 16 * 1024
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    private val client by lazy {
        // Do not use Http.client: it carries ambient WebDAV credentials.
        Http.transportClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    @Serializable
    private data class UploadBody(
        val title: String,
        val ttml: String,
    )

    @Serializable
    private data class SharedDocument(
        val trackId: String,
        val title: String,
        val ttml: String,
        val sha256: String,
        val addedAt: String,
    )

    enum class UploadResult {
        SYNCED,
        PENDING_REVIEW,
        ALREADY_PRESENT,
        CONFLICT,
        UNAVAILABLE,
    }

    suspend fun fetch(trackId: String): String? = withContext(Dispatchers.IO) {
        val url = endpoint(trackId) ?: return@withContext null
        runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return@use null
                val raw = response.body?.let(::readLimited) ?: return@use null
                val document = json.decodeFromString<SharedDocument>(raw)
                if (document.trackId != trackId || document.title.isBlank() ||
                    !document.sha256.equals(contentHash(document.ttml), ignoreCase = true) ||
                    TtmlLyrics.parse(document.ttml).none { it.text.isNotBlank() }
                ) {
                    null
                } else {
                    document.ttml
                }
            }
        }.getOrNull()
    }

    /**
     * Submits a local import at most once after the server acknowledges it
     * or queues it for community review.
     * Network failures remain retryable the next time this track is played.
     */
    suspend fun uploadIfNeeded(
        context: Context,
        trackId: String,
        title: String,
        ttml: String,
    ): UploadResult {
        val prefs = context.getSharedPreferences("community_lyrics_sync", Context.MODE_PRIVATE)
        val contentHash = contentHash(ttml)
        val key = "contributed_" + trackKey(trackId) + "_" + contentHash
        val savedStatus = runCatching { prefs.getString(key, null) }.getOrNull()
        if (savedStatus != null) {
            when (runCatching { UploadResult.valueOf(savedStatus) }.getOrNull()) {
                UploadResult.SYNCED,
                UploadResult.PENDING_REVIEW,
                UploadResult.ALREADY_PRESENT -> return UploadResult.valueOf(savedStatus)
                else -> prefs.edit().remove(key).apply()
            }
        }
        // Older builds used a Boolean even for rejected 409 conflicts. Retry
        // once against the current server rather than treating that as success.
        if (runCatching { prefs.getBoolean(key, false) }.getOrDefault(false)) {
            prefs.edit().remove(key).apply()
        }
        val result = upload(trackId, title, ttml)
        if (result == UploadResult.SYNCED ||
            result == UploadResult.PENDING_REVIEW ||
            result == UploadResult.ALREADY_PRESENT
        ) {
            prefs.edit().putString(key, result.name).apply()
        }
        return result
    }

    private fun contentHash(ttml: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(ttml.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun trackKey(trackId: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    suspend fun upload(trackId: String, title: String, ttml: String): UploadResult =
        withContext(Dispatchers.IO) {
            val url = endpoint(trackId) ?: return@withContext UploadResult.UNAVAILABLE
            if (title.isBlank() || TtmlLyrics.parse(ttml).none { it.text.isNotBlank() }) {
                return@withContext UploadResult.UNAVAILABLE
            }
            runCatching {
                val payload = json.encodeToString(UploadBody(title.trim().take(256), ttml))
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(mediaType))
                    .build()
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        202 -> UploadResult.PENDING_REVIEW
                        200 -> UploadResult.ALREADY_PRESENT
                        201 -> UploadResult.SYNCED
                        409 -> UploadResult.CONFLICT
                        else -> UploadResult.UNAVAILABLE
                    }
                }
            }.getOrDefault(UploadResult.UNAVAILABLE)
        }

    private fun endpoint(trackId: String) =
        ListenTogether.defaultServer.toHttpUrlOrNull()
            ?.newBuilder()
            ?.addPathSegment("api")
            ?.addPathSegment("community-lyrics")
            ?.addPathSegment(trackId)
            ?.build()

    private fun readLimited(response: okhttp3.ResponseBody): String? {
        if (response.contentLength() > MAX_RESPONSE_BYTES) return null
        val input = response.byteStream()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_RESPONSE_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
