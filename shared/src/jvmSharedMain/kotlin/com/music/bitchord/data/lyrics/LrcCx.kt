package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/**
 * LrcAPI (api.lrc.cx) — a catalogue that can return Apple-style TTML or LRC.
 *
 * Candidates are accepted only when title and artist identify the requested
 * song and the published runtime is compatible. Word-timed TTML is preferred;
 * ordinary LRC remains a useful fallback.
 */
object LrcCx {
    private const val ENDPOINT = "https://api.lrc.cx/jsonapi"

    @Serializable
    internal data class Hit(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val duration: Double? = null,
        val lrc: String? = null,
        @SerialName("lrc_ttml") val lrcTtml: String? = null,
        val score: Double? = null,
    )

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        if (title.isBlank() || artist.isBlank() || durationMs <= 0L) return@withContext null

        val url = ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("title", title)
            .addQueryParameter("artist", artist)
            .apply { if (!album.isNullOrBlank()) addQueryParameter("album", album) }
            .build()

        val body = lyricsGet(url.toString()) ?: return@withContext null
        val hits = runCatching { lyricsJson.decodeFromString<List<Hit>>(body) }.getOrNull()
            ?: return@withContext null

        for (hit in rankedHits(hits, title, artist, durationMs)) {
            val timed = hit.lrcTtml
                ?.takeIf(String::isNotBlank)
                ?.let(TtmlLyrics::parse)
                ?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
            if (timed != null) return@withContext timed

            val fallback = hit.lrc
                ?.takeIf(String::isNotBlank)
                ?.let(ProviderLyrics::parse)
                ?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
            if (fallback != null) return@withContext fallback
        }

        null
    }

    /** Exposed internally so the matching rules can be tested without HTTP. */
    internal fun rankedHits(
        hits: List<Hit>,
        title: String,
        artist: String,
        durationMs: Long,
    ): List<Hit> = hits
        .filter { isCompatible(it, title, artist, durationMs) }
        .sortedWith(
            compareBy<Hit> { if (it.lrcTtml.isNullOrBlank()) 1 else 0 }
                .thenByDescending { it.score ?: 0.0 }
                .thenBy { abs((asMillis(it.duration) ?: durationMs) - durationMs) },
        )

    internal fun isCompatible(
        hit: Hit,
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean = lyricsCandidateMatches(
        title = title,
        artist = artist,
        durationMs = durationMs,
        candidateTitle = hit.title,
        candidateArtist = hit.artist,
        candidateDurationMs = asMillis(hit.duration),
        durationToleranceMs = 5_000L,
    )

    private fun asMillis(value: Double?): Long? {
        if (value == null || value <= 0.0) return null
        // The API has returned both seconds and milliseconds over time.
        return if (value > 1_000.0) value.toLong() else (value * 1_000.0).toLong()
    }
}
