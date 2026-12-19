package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/**
 * NetEase Cloud Music lyrics.
 *
 * NetEase YRC is millisecond word/syllable timing and is already understood by
 * [KaraokeLrc]. If YRC is unavailable or malformed, ordinary LRC is used.
 * A search result must match the requested title, artist and runtime before
 * its lyrics endpoint is queried.
 */
object NetEase {
    private const val SEARCH_ENDPOINT = "https://music.163.com/api/search/get"
    private const val LYRICS_ENDPOINT = "https://music.163.com/api/song/lyric"
    private const val DURATION_TOLERANCE_MS = 8_000L
    private const val INSTRUMENTAL_NOTICE = "纯音乐"

    @Serializable
    private data class SearchResponse(val result: SearchResult? = null)

    @Serializable
    private data class SearchResult(val songs: List<SearchSong> = emptyList())

    @Serializable
    private data class SearchSong(
        val id: Long = 0L,
        val name: String = "",
        val duration: Long = 0L,
        val artists: List<SearchArtist> = emptyList(),
        val alias: List<String> = emptyList(),
    )

    @Serializable
    private data class SearchArtist(val name: String = "")

    @Serializable
    private data class LyricsResponse(
        val yrc: LyricDocument? = null,
        val lrc: LyricDocument? = null,
    )

    @Serializable
    private data class LyricDocument(val lyric: String? = null)

    internal data class SongCandidate(
        val id: Long,
        val name: String,
        val aliases: List<String>,
        val artists: List<String>,
        val durationMs: Long,
    )

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        if (title.isBlank() || artist.isBlank() || durationMs <= 0L) return@withContext null

        val candidates = search(title.forLyricsSearch(), artist.artistForLyricsSearch(), album)
            ?: return@withContext null
        val matched = bestSong(candidates, title, artist, durationMs)
            ?: return@withContext null

        val url = LYRICS_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("id", matched.id.toString())
            .addQueryParameter("lv", "1")
            .addQueryParameter("yv", "1")
            .build()
        val body = lyricsGet(url.toString()) ?: return@withContext null
        parseLyricsResponse(body)
    }

    private fun search(title: String, artist: String, album: String?): List<SongCandidate>? {
        val query = listOf(title, artist, album.orEmpty()).filter(String::isNotBlank).joinToString(" ")
        val url = SEARCH_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .addQueryParameter("type", "1")
            .addQueryParameter("limit", "10")
            .build()
        val body = lyricsGet(url.toString()) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<SearchResponse>(body) }.getOrNull()
            ?: return null

        return response.result?.songs.orEmpty().mapNotNull { song ->
            if (song.id <= 0L) return@mapNotNull null
            SongCandidate(
                id = song.id,
                name = song.name,
                aliases = song.alias,
                artists = song.artists.map(SearchArtist::name),
                durationMs = song.duration.takeIf { it > 0L } ?: 0L,
            )
        }
    }

    /** Strict matching prevents a same-artist, same-runtime song from winning. */
    internal fun bestSong(
        candidates: List<SongCandidate>,
        title: String,
        artist: String,
        durationMs: Long,
    ): SongCandidate? = candidates
        .filter { candidate ->
            candidate.id > 0L &&
                (listOf(candidate.name) + candidate.aliases).any { candidateTitle ->
                    lyricsCandidateMatches(
                        title = title,
                        artist = artist,
                        durationMs = durationMs,
                        candidateTitle = candidateTitle,
                        candidateArtist = candidate.artists.joinToString(", "),
                        candidateDurationMs = candidate.durationMs.takeIf { it > 0L },
                        durationToleranceMs = DURATION_TOLERANCE_MS,
                    )
                }
        }
        .minByOrNull { candidate ->
            if (candidate.durationMs > 0L) abs(candidate.durationMs - durationMs) else Long.MAX_VALUE
        }

    /** Prefer YRC word timing, then fall back to line-timed LRC. */
    internal fun parseLyricsResponse(raw: String): List<LyricLine>? {
        val response = runCatching { lyricsJson.decodeFromString<LyricsResponse>(raw) }.getOrNull()
            ?: return null

        val wordTimed = response.yrc?.lyric
            ?.takeIf(String::isNotBlank)
            ?.let(KaraokeLrc::parse)
            ?.takeIf(::hasSungWords)
        if (wordTimed != null) return wordTimed

        return response.lrc?.lyric
            ?.takeIf(String::isNotBlank)
            ?.let(LrcLib::parseLrc)
            ?.takeIf(::hasSungWords)
    }

    private fun hasSungWords(lines: List<LyricLine>): Boolean {
        val sung = lines.filter { it.text.isNotBlank() }
        return sung.isNotEmpty() && sung.none { line ->
            line.text.contains(INSTRUMENTAL_NOTICE, ignoreCase = true)
        }
    }
}
