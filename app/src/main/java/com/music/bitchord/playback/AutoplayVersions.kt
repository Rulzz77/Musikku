package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import java.util.Locale

private data class SongVersionKey(
    val artists: Set<String>,
    val title: String,
    val hasKnownVersionSuffix: Boolean,
)

private const val VERSION_LABEL =
    """(?:live(?:\s+(?:at|from|in)\s+.+)?|acoustic|instrumental|karaoke|official\s+(?:audio|video)|music\s+video|lyric(?:s)?\s+video|visuali[sz]er|sped[\s-]*up|slowed(?:\s*(?:\+|&)\s*reverb)?|nightcore|reverb|remaster(?:ed)?|demo|radio\s+edit|extended(?:\s+version)?|unplugged|session|piano\s+version|orchestral\s+version|stripped(?:\s+version)?)"""

private val BRACKETED_VERSION_SUFFIX =
    Regex("""\s*[\(\[【（]\s*$VERSION_LABEL\s*[\)\]】）]\s*$""", RegexOption.IGNORE_CASE)

private val DASH_VERSION_SUFFIX =
    Regex("""\s+[-–—:|]\s*$VERSION_LABEL\s*$""", RegexOption.IGNORE_CASE)

private val PLAIN_VERSION_SUFFIX =
    Regex("""\s+$VERSION_LABEL\s*$""", RegexOption.IGNORE_CASE)

private val VERSION_PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
private val VERSION_SPACES = Regex("""\s+""")

private fun normalizeVersionTitle(raw: String): String = raw.lowercase(Locale.ROOT)
    .replace(VERSION_PUNCTUATION, " ")
    .replace(VERSION_SPACES, " ")
    .trim()

/**
 * Groups only explicit alternate-cut labels. Remix and cover are intentionally
 * absent: MusikKu treats those as distinct recordings in its existing matcher.
 */
private fun Song.versionKey(): SongVersionKey? {
    val artists = QueueBuilder.artistSet(artist)
    if (artists.isEmpty()) return null

    var baseTitle = title.trim()
    var hasKnownVersionSuffix = false
    // Strip more than one explicit trailing label, e.g. "Live (Official Video)".
    repeat(3) {
        val next = when {
            BRACKETED_VERSION_SUFFIX.containsMatchIn(baseTitle) ->
                BRACKETED_VERSION_SUFFIX.replace(baseTitle, "")
            DASH_VERSION_SUFFIX.containsMatchIn(baseTitle) ->
                DASH_VERSION_SUFFIX.replace(baseTitle, "")
            PLAIN_VERSION_SUFFIX.containsMatchIn(baseTitle) ->
                PLAIN_VERSION_SUFFIX.replace(baseTitle, "")
            else -> baseTitle
        }
        if (next != baseTitle) {
            baseTitle = next
            hasKnownVersionSuffix = true
        }
    }
    val normalized = normalizeVersionTitle(baseTitle)
    if (normalized.isBlank()) return null


    return SongVersionKey(
        artists = artists,
        title = normalized,
        hasKnownVersionSuffix = hasKnownVersionSuffix,
    )
}

private fun sameVersionGroup(a: SongVersionKey, b: SongVersionKey): Boolean =
    a.title == b.title && a.artists.any { it in b.artists }

/**
 * Filters only incoming suggestions. Existing queue entries are never removed,
 * reordered or replaced; a later preferred result may replace an earlier
 * recommendation in the same group while retaining that group's position.
 */
internal fun groupAutoplayVersions(
    existing: List<Song>,
    candidates: List<Song>,
    preferVideos: Boolean = false,
): List<Song> {
    val queued = existing.mapNotNull(Song::versionKey)
    val selected = mutableListOf<Pair<Song, SongVersionKey?>>()

    for (song in candidates) {
        val key = song.versionKey()
        if (key == null) {
            selected += song to null
            continue
        }
        if (queued.any { sameVersionGroup(it, key) }) continue

        val existingIndex = selected.indexOfFirst { (_, other) ->
            other != null && sameVersionGroup(other, key)
        }
        if (existingIndex >= 0) {
            val (oldSong, oldKey) = selected[existingIndex]
            val candidateIsPreferred = when {
                oldKey == null -> false
                song.isVideo != oldSong.isVideo -> song.isVideo == preferVideos
                key.hasKnownVersionSuffix != oldKey.hasKnownVersionSuffix -> !key.hasKnownVersionSuffix
                else -> song.title.length < oldSong.title.length
            }
            if (candidateIsPreferred) {
                selected[existingIndex] = song to key
            }
        } else {
            selected += song to key
        }
    }

    return selected.map { it.first }
}
