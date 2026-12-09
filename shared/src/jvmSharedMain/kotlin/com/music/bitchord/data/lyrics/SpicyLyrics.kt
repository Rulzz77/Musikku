package com.music.bitchord.data.lyrics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Spicy Lyrics access is routed through MusikKu's own backend. The secret API
 * key stays there; this client only sends track metadata and receives the
 * response meant to be displayed inside the player.
 *
 * Responses are deliberately not written to PersistentLyricsCache or audio
 * tags. The provider's terms allow in-app cache for at most 30 days, but an
 * in-memory result for the currently open player needs no persistent copy.
 */
internal object SpicyLyrics {

    data class Result(
        val lines: List<LyricLine>,
        val attribution: LyricsAttribution,
    )

    fun requestUrl(
        endpoint: String,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
    ): String? {
        if (endpoint.isBlank() || title.isBlank() || artist.isBlank() || durationMs <= 0L) return null
        val base = endpoint.toHttpUrlOrNull() ?: return null
        return base.newBuilder()
            .addQueryParameter("title", title.take(200))
            .addQueryParameter("artist", artist.take(200))
            .apply { album?.takeIf(String::isNotBlank)?.let { addQueryParameter("album", it.take(200)) } }
            .addQueryParameter("duration", (durationMs / 1000.0).toString())
            .build()
            .toString()
    }

    fun parse(response: String): Result? = runCatching {
        val root = lyricsJson.parseToJsonElement(response).jsonObject
        if (root["Status"]?.jsonPrimitive?.intOrNull != 200) return null
        val body = root["Body"]?.jsonObject ?: return null
        val syncType = body["Type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isSyllableSynced = syncType.equals("Syllable", ignoreCase = true)
        val content = body["Content"]?.jsonArray ?: return null

        val lines = content.mapNotNull { element ->
            val vocal = element.jsonObject
            if (!vocal["Type"]?.jsonPrimitive?.contentOrNull.equals("Vocal", ignoreCase = true)) {
                return@mapNotNull null
            }
            val lead = vocal["Lead"]?.jsonObject ?: return@mapNotNull null
            val parsedLead = parseVoice(lead, isSyllableSynced) ?: return@mapNotNull null
            val alignment = if (vocal["OppositeAligned"]?.jsonPrimitive?.booleanOrNull == true) {
                LyricAlignment.End
            } else {
                LyricAlignment.Start
            }
            val background = vocal["Background"]?.jsonArray
                ?.firstOrNull()
                ?.let { parseVoice(it.jsonObject, isSyllableSynced) }
                ?.copy(alignment = alignment)
            parsedLead.copy(alignment = alignment, background = background)
        }.sortedBy(LyricLine::timeMs)

        if (lines.none { it.text.isNotBlank() }) return null

        val source = body["source"]?.jsonPrimitive?.contentOrNull
            ?.takeIf(String::isNotBlank)
        val providerName = when (source?.lowercase()) {
            "spicy_lyrics" -> "Spicy Lyrics"
            "apple_music" -> "Apple Music"
            null -> "Unknown source"
            else -> source.replace('_', ' ').split(' ')
                .filter(String::isNotBlank)
                .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        }
        val attribution = if (source.equals("spicy_lyrics", ignoreCase = true)) {
            val upload = body["UploadAttribution"]?.jsonObject
            LyricsAttribution(
                providerName = providerName,
                uploader = upload?.get("Uploader")?.jsonObject?.toContributor(),
                maker = upload?.get("Maker")?.jsonObject?.toContributor(),
            )
        } else {
            LyricsAttribution(providerName = providerName)
        }

        Result(lines = lines, attribution = attribution)
    }.getOrNull()

    private fun parseVoice(voice: JsonObject, syllableSynced: Boolean): LyricLine? {
        val rawSyllables = voice["Syllables"]?.jsonArray.orEmpty()
        val runs = rawSyllables.mapNotNull { element ->
            val syllable = element.jsonObject
            val text = syllable["Text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val start = syllable["StartTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs() ?: 0L
            val end = syllable["EndTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs() ?: start
            // IsPartOfWord is true while this run continues the current word.
            // A false value marks the word boundary for wordsFromRuns().
            val continuesWord = syllable["IsPartOfWord"]?.jsonPrimitive?.booleanOrNull == true
            TimedRun(start, end, text + if (continuesWord) "" else " ")
        }

        val text = when {
            runs.isNotEmpty() -> runs.joinToString("") { it.raw }.trim()
            else -> voice["Text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        if (text.isBlank()) return null

        val startMs = voice["StartTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs()
            ?: runs.minOfOrNull(TimedRun::startMs)
            ?: 0L
        val endMs = voice["EndTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs()
            ?: runs.maxOfOrNull(TimedRun::endMs)
        val words = if (syllableSynced && runs.isNotEmpty()) {
            wordsFromRuns(runs, spacingIsExplicit = true)
        } else {
            emptyList()
        }

        return LyricLine(
            timeMs = startMs,
            text = text,
            words = words,
            sungUntilMs = endMs?.takeIf { it > startMs },
        )
    }

    private fun JsonObject.toContributor(): LyricsContributor? {
        val name = this["username"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf(String::isNotBlank) ?: return null
        val url = this["url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { value -> value.startsWith("https://") } ?: return null
        return LyricsContributor(name = name, url = url)
    }

    private fun Double.secondsToMs(): Long =
        (this * 1000.0).toLong().coerceAtLeast(0L)
}
