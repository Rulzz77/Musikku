package com.music.bitchord.data.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Parses portable playlist exports into the same source-track shape used by
 * the existing Spotify matcher. No provider credentials or API are required.
 *
 * Supported inputs are M3U/M3U8, CSV, TSV, JSON track lists and plain text
 * ("Artist - Title"). The parser intentionally extracts metadata only; it
 * never tries to open an arbitrary path found inside a playlist file.
 */
object PlaylistFileParser {
    const val MAX_TEXT_CHARS = 4 * 1024 * 1024
    const val MAX_TRACKS = 5_000

    data class ParsedPlaylist(
        val title: String,
        val tracks: List<SpotifyImportTrack>,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val titleKeys = listOf(
        "track name", "track_name", "trackname", "song name", "song_name",
        "title", "track", "song", "name",
    )
    private val artistKeys = listOf(
        "artist name(s)", "artist names", "artist_name", "artistname",
        "artists", "artist", "performer", "creator",
    )
    private val albumKeys = listOf("album name", "album_name", "album", "release")
    private val durationKeys = listOf(
        "duration (ms)", "duration_ms", "durationms", "duration", "length",
        "duration seconds", "duration_seconds",
    )

    fun parse(fileName: String, text: String): ParsedPlaylist {
        require(text.length <= MAX_TEXT_CHARS) {
            "Playlist file is too large. The maximum supported size is 4 MB."
        }
        val trimmed = text.removePrefix("\uFEFF").trim()
        require(trimmed.isNotEmpty()) { "The selected playlist file is empty." }

        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val (title, tracks) = when {
            extension in setOf("m3u", "m3u8") || trimmed.startsWith("#EXTM3U", ignoreCase = true) ->
                parseM3u(trimmed)
            extension == "json" || trimmed.startsWith("{") || trimmed.startsWith("[") ->
                parseJson(trimmed)
            extension in setOf("csv", "tsv") || looksDelimited(trimmed) ->
                parseDelimited(trimmed, if (extension == "tsv") '\t' else detectDelimiter(trimmed))
            else -> parseText(trimmed)
        }

        val deduplicated = tracks
            .asSequence()
            .filter { it.title.isNotBlank() }
            .distinctBy { normalize(it.title) to normalize(it.artist) }
            .take(MAX_TRACKS + 1)
            .toList()
        require(deduplicated.size <= MAX_TRACKS) {
            "This playlist contains more than $MAX_TRACKS tracks. Split it into smaller files and try again."
        }
        require(deduplicated.isNotEmpty()) {
            "No recognizable tracks were found. Use a CSV, TSV, M3U, JSON, or text playlist export."
        }

        return ParsedPlaylist(
            title = title?.takeIf(String::isNotBlank) ?: cleanFileTitle(fileName),
            tracks = deduplicated,
        )
    }

    private fun parseM3u(text: String): Pair<String?, List<SpotifyImportTrack>> {
        val tracks = mutableListOf<SpotifyImportTrack>()
        var pendingDurationMs: Long? = null
        var title: String? = null

        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#PLAYLIST:", ignoreCase = true) ->
                    title = line.substringAfter(':').trim().takeIf(String::isNotBlank)
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val metadata = line.substringAfter(':')
                    val seconds = metadata.substringBefore(',').trim().toDoubleOrNull()
                    pendingDurationMs = seconds?.takeIf { it >= 0.0 }?.let { (it * 1_000.0).toLong() }
                    val display = metadata.substringAfter(',', "").trim()
                    if (display.isNotBlank()) tracks += parseDisplayTrack(display, pendingDurationMs)
                }
                line.startsWith("#") -> Unit
                pendingDurationMs != null -> {
                    // EXTINF already supplied the human-readable title. Do not
                    // treat the following file path as another track.
                    pendingDurationMs = null
                }
                else -> {
                    val name = line.substringAfterLast('/').substringAfterLast('\\')
                        .substringBeforeLast('.', line.substringAfterLast('/').substringAfterLast('\\'))
                        .trim()
                    if (name.isNotBlank()) tracks += parseDisplayTrack(name, null)
                }
            }
        }
        return title to tracks
    }

    private fun parseDelimited(text: String, delimiter: Char): Pair<String?, List<SpotifyImportTrack>> {
        val rows = readDelimitedRows(text, delimiter)
            .filter { row -> row.any(String::isNotBlank) }
        if (rows.isEmpty()) return null to emptyList()

        val normalizedHeaders = rows.first().map(::normalizeHeader)
        val titleIndex = findColumn(normalizedHeaders, titleKeys)
        val artistIndex = findColumn(normalizedHeaders, artistKeys)
        val albumIndex = findColumn(normalizedHeaders, albumKeys)
        val durationIndex = findColumn(normalizedHeaders, durationKeys)
        val hasHeader = titleIndex >= 0

        val columns = if (hasHeader) {
            PlaylistColumns(
                title = titleIndex,
                artist = artistIndex,
                album = albumIndex,
                duration = durationIndex,
                durationHeader = normalizedHeaders.getOrNull(durationIndex).orEmpty(),
            )
        } else {
            PlaylistColumns(
                title = 0,
                artist = 1.takeIf { (rows.firstOrNull()?.size ?: 0) > 1 } ?: -1,
                album = 2.takeIf { (rows.firstOrNull()?.size ?: 0) > 2 } ?: -1,
                duration = -1,
                durationHeader = "",
            )
        }

        val dataRows = if (hasHeader) rows.drop(1) else rows
        val tracks = dataRows.mapNotNull { row ->
            val title = row.getOrNull(columns.title).orEmpty().trim()
            if (title.isBlank()) return@mapNotNull null
            val artist = row.getOrNull(columns.artist).orEmpty().trim()
            val album = row.getOrNull(columns.album).orEmpty().trim().takeIf(String::isNotBlank)
            val duration = row.getOrNull(columns.duration).orEmpty()
            SpotifyImportTrack(
                title = title,
                artist = artist,
                album = album,
                durationMs = parseDurationMs(duration, columns.durationHeader),
            )
        }
        return null to tracks
    }

    private fun parseJson(text: String): Pair<String?, List<SpotifyImportTrack>> {
        val root = runCatching { json.parseToJsonElement(text) }
            .getOrElse { throw IllegalArgumentException("The JSON playlist file is not valid: ${it.message.orEmpty()}") }
        val rootTitle = (root as? JsonObject)?.let { obj ->
            firstString(obj, listOf("playlistName", "playlist_name", "name", "title"))
        }
        val tracks = mutableListOf<SpotifyImportTrack>()
        collectJsonTracks(root, tracks)
        return rootTitle to tracks
    }

    private fun collectJsonTracks(element: JsonElement, tracks: MutableList<SpotifyImportTrack>) {
        when (element) {
            is JsonObject -> {
                val keys = element.keys.map { it.lowercase(Locale.ROOT) }.toSet()
                val isCollectionContainer = keys.any {
                    it in setOf("tracks", "songs", "items", "data", "results", "entries")
                }
                val hasTrackTitle = keys.any { key -> titleKeys.any { normalizeHeader(it) == normalizeHeader(key) } }
                val hasArtist = keys.any { key -> artistKeys.any { normalizeHeader(it) == normalizeHeader(key) } }
                if (!isCollectionContainer && hasTrackTitle && (hasArtist || keys.any { it in setOf("duration", "duration_ms", "album") })) {
                    jsonTrack(element)?.let(tracks::add)
                }
                element.entries
                    .filter { (key, _) ->
                        key.lowercase(Locale.ROOT) in setOf(
                            "tracks", "songs", "items", "data", "results", "entries", "track",
                        )
                    }
                    .forEach { (_, child) -> collectJsonTracks(child, tracks) }
            }
            is JsonArray -> element.forEach { child -> collectJsonTracks(child, tracks) }
            else -> Unit
        }
        require(tracks.size <= MAX_TRACKS + 1) {
            "This playlist contains more than $MAX_TRACKS tracks. Split it into smaller files and try again."
        }
    }

    private fun jsonTrack(obj: JsonObject): SpotifyImportTrack? {
        val title = firstString(obj, titleKeys) ?: return null
        val artist = firstArtistString(obj, artistKeys).orEmpty()
        val album = firstString(obj, albumKeys) ?: (obj["album"] as? JsonObject)?.let { firstString(it, listOf("name", "title")) }
        val durationEntry = durationKeys.firstNotNullOfOrNull { key ->
            obj.entries.firstOrNull { normalizeHeader(it.key) == normalizeHeader(key) }
        }
        val durationHeader = durationEntry?.key?.let(::normalizeHeader).orEmpty()
        val duration = durationEntry?.value?.primitiveText().orEmpty()
        return SpotifyImportTrack(
            title = title,
            artist = artist,
            album = album,
            durationMs = parseDurationMs(duration, durationHeader),
        )
    }

    private fun firstArtistString(obj: JsonObject, keys: List<String>): String? {
        val entry = keys.firstNotNullOfOrNull { key ->
            obj.entries.firstOrNull { normalizeHeader(it.key) == normalizeHeader(key) }
        } ?: return null
        return when (val value = entry.value) {
            is JsonArray -> value.mapNotNull { item ->
                when (item) {
                    is JsonObject -> firstString(item, listOf("name", "artist", "title"))
                    else -> item.primitiveText()
                }
            }.filter(String::isNotBlank).joinToString(", ").takeIf(String::isNotBlank)
            is JsonObject -> firstString(value, listOf("name", "artist", "title"))
            else -> value.primitiveText()
        }?.trim()?.takeIf(String::isNotBlank)
    }

    private fun firstString(obj: JsonObject, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { key ->
            obj.entries.firstOrNull { normalizeHeader(it.key) == normalizeHeader(key) }
                ?.value?.primitiveText()?.trim()?.takeIf(String::isNotBlank)
        }

    private fun JsonElement.primitiveText(): String? = when (this) {
        is JsonPrimitive -> contentOrNull
        else -> null
    }

    private fun parseText(text: String): Pair<String?, List<SpotifyImportTrack>> {
        val tracks = text.lineSequence().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isBlank() || line.startsWith("#") || line.startsWith("//")) return@mapNotNull null
            if (normalizeHeader(line) in setOf("artist title", "title artist", "tracklist")) return@mapNotNull null
            val cleaned = line.replace(Regex("^\\s*(?:\\[\\d+\\]\\s*|\\d{1,3}\\s*[.)\\-:]\\s*|\\d{1,3}\\s+)"), "")
                .trim()
                .trimStart('-', '*', '•')
                .trim()
            cleaned.takeIf(String::isNotBlank)?.let { parseDisplayTrack(it, null) }
        }.toList()
        return null to tracks
    }

    private fun parseDisplayTrack(display: String, durationMs: Long?): SpotifyImportTrack {
        val cleaned = display.trim().replace(Regex("^\\s*(?:\\[\\d+\\]\\s*|\\d{1,3}\\s*[.)\\-:]\\s*|\\d{1,3}\\s+)"), "")
        val separators = listOf(" - ", " — ", " – ", " | ", " / ")
        val split = separators.firstNotNullOfOrNull { separator ->
            val index = cleaned.indexOf(separator)
            if (index > 0 && index + separator.length < cleaned.length) {
                cleaned.substring(0, index).trim() to cleaned.substring(index + separator.length).trim()
            } else null
        }
        return SpotifyImportTrack(
            title = split?.second ?: cleaned,
            artist = split?.first.orEmpty(),
            durationMs = durationMs,
        )
    }

    private data class PlaylistColumns(
        val title: Int,
        val artist: Int,
        val album: Int,
        val duration: Int,
        val durationHeader: String,
    )

    private fun readDelimitedRows(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char == '"' && quoted && index + 1 < text.length && text[index + 1] == '"' -> {
                    field.append('"')
                    index++
                }
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> {
                    row += field.toString()
                    field.setLength(0)
                }
                (char == '\n' || char == '\r') && !quoted -> {
                    row += field.toString()
                    field.setLength(0)
                    rows += row
                    row = mutableListOf()
                    if (char == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
                }
                else -> field.append(char)
            }
            index++
        }
        require(!quoted) { "The CSV/TSV file has an unfinished quoted field." }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row += field.toString()
            rows += row
        }
        return rows
    }

    private fun looksDelimited(text: String): Boolean {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        return firstLine.count { it == ',' } >= 1 ||
            firstLine.count { it == '\t' } >= 1 ||
            firstLine.count { it == ';' } >= 1
    }

    private fun detectDelimiter(text: String): Char {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        return listOf(',', '\t', ';').maxByOrNull { delimiter -> firstLine.count { it == delimiter } } ?: ','
    }

    private fun findColumn(headers: List<String>, aliases: List<String>): Int =
        headers.indexOfFirst { header -> aliases.any { normalizeHeader(it) == header } }

    private fun normalizeHeader(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

    private fun parseDurationMs(value: String, header: String): Long? {
        val trimmed = value.trim()
        if (trimmed.isBlank()) return null
        val clockParts = trimmed.split(':')
        if (clockParts.size in 2..3) {
            val numbers = clockParts.map { it.toLongOrNull() ?: return null }
            val seconds = if (numbers.size == 2) numbers[0] * 60 + numbers[1]
            else numbers[0] * 3_600 + numbers[1] * 60 + numbers[2]
            return (seconds * 1_000L).takeIf { it > 0L }
        }
        val numeric = trimmed.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return null
        val millis = if (header.contains("ms") || numeric > 10_000.0) numeric else numeric * 1_000.0
        return millis.toLong().takeIf { it > 0L }
    }

    private fun cleanFileTitle(fileName: String): String =
        fileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.')
            .trim()
            .ifBlank { "Imported playlist" }
}
