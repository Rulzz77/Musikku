package com.music.bitchord.data.lyrics

import kotlinx.serialization.json.JsonArray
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

        // Syllable and Line results use Content. A Line result puts Text and
        // timing directly on each entry; a Syllable result puts them in Lead.
        val content = body["Content"]?.jsonArray.orEmpty()
        val defaultAgent = content.mapNotNull { element ->
            val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            item.string("Agent") ?: runCatching { item["Lead"]?.jsonObject?.string("Agent") }.getOrNull()
        }.firstOrNull()
        val timedLines = content.mapNotNull { element ->
            val item = element.jsonObject
            if (item["Type"]?.jsonPrimitive?.contentOrNull.equals("Interlude", ignoreCase = true)) {
                return@mapNotNull null
            }
            val lead = item["Lead"]?.jsonObject
            val agent = item.string("Agent") ?: lead?.string("Agent")
            val opposite = item["OppositeAligned"]?.jsonPrimitive?.booleanOrNull
                ?: (agent != null && defaultAgent != null && agent != defaultAgent)
            val alignment = if (opposite) LyricAlignment.End else LyricAlignment.Start
            if (lead == null) {
                parseVoice(item, syllableSynced = false)?.copy(alignment = alignment)
            } else {
                val parsedLead = parseVoice(lead, isSyllableSynced) ?: return@mapNotNull null
                val background = item["Background"]?.jsonArray
                    ?.firstNotNullOfOrNull { candidate ->
                        runCatching { parseVoice(candidate.jsonObject, isSyllableSynced) }.getOrNull()
                    }
                    ?.copy(alignment = alignment)
                parsedLead.copy(alignment = alignment, background = background)
            }
        }.sortedBy(LyricLine::timeMs)

        // Static responses are represented separately by Lines[].Text, not
        // Content[].Lead. They still belong in the player, just without timing.
        val staticLines = body["Lines"]?.jsonArray.orEmpty().mapNotNull { element ->
            val item = element.jsonObject
            val text = item.string("Text") ?: return@mapNotNull null
            text.takeIf(String::isNotBlank)?.let { LyricLine(timeMs = 0L, text = it) }
        }
        val lines = timedLines.ifEmpty { staticLines }
        if (lines.none { it.text.isNotBlank() }) return null

        val rawSource = body.string("source")
        val attribution = LyricsAttribution(
            providerName = "Spicy Lyrics",
            originName = rawSource?.let(::originName) ?: "Unknown source",
            uploader = body["UploadAttribution"]?.jsonObject
                ?.get("Uploader")?.let(::parseContributor),
            maker = body["UploadAttribution"]?.jsonObject
                ?.get("Maker")?.let(::parseContributor),
            songwriters = body["SongWriters"]?.jsonArray.orEmpty()
                .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) },
        )

        Result(lines = lines, attribution = attribution)
    }.getOrNull()

    private fun parseVoice(voice: JsonObject, syllableSynced: Boolean): LyricLine? {
        val rawSyllables = voice["Syllables"]?.jsonArray.orEmpty()
        val runs = rawSyllables.mapNotNull { element ->
            val syllable = element.jsonObject
            val text = syllable.string("Text") ?: return@mapNotNull null
            val start = syllable["StartTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs() ?: 0L
            val end = syllable["EndTime"]?.jsonPrimitive?.doubleOrNull?.secondsToMs() ?: start
            // IsPartOfWord marks whether this syllable joins the next one.
            // A false value ends the current word; the trailing space becomes
            // the boundary consumed by wordsFromRuns().
            val continuesWord = syllable["IsPartOfWord"]?.jsonPrimitive?.booleanOrNull == true
            TimedRun(start, end, text + if (continuesWord) "" else " ")
        }

        val text = when {
            runs.isNotEmpty() -> runs.joinToString("") { it.raw }.trim()
            else -> voice.string("Text").orEmpty()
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

    private fun parseContributor(element: kotlinx.serialization.json.JsonElement): LyricsContributor? {
        if (element is kotlinx.serialization.json.JsonPrimitive) {
            val name = element.contentOrNull?.trim()?.takeIf(String::isNotBlank) ?: return null
            return LyricsContributor(name = name)
        }
        val item = runCatching { element.jsonObject }.getOrNull() ?: return null
        val name = sequenceOf("username", "Username", "name", "Name")
            .mapNotNull { key -> item.string(key) }
            .firstOrNull(String::isNotBlank) ?: return null
        val url = sequenceOf("url", "Url", "profileUrl", "ProfileUrl")
            .mapNotNull { key -> item.string(key) }
            .firstOrNull { it.startsWith("https://") }
        return LyricsContributor(name = name, url = url)
    }

    private fun JsonObject.string(name: String): String? =
        this[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotBlank)

    private fun originName(source: String): String = when (
        source.trim().lowercase().replace('-', '_').replace(' ', '_')
    ) {
        "spicy_lyrics", "spicy", "community", "spl" -> "Spicy Lyrics Community"
        "apple", "apple_music", "am", "aml" -> "Apple Music"
        "spotify", "spotify_lyrics", "spt" -> "Spotify"
        "uns", "unison" -> "Unison"
        "musixmatch" -> "Musixmatch"
        else -> source.trim()
    }

    private fun Double.secondsToMs(): Long =
        (this * 1000.0).toLong().coerceAtLeast(0L)
}
