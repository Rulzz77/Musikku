package com.music.bitchord.playback

import com.music.bitchord.data.model.Song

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
    Regex("""\s+[-–—:]\s*$VERSION_LABEL\s*$""", RegexOption.IGNORE_CASE)

/**
 * Groups only explicit alternate-cut labels. Remix and cover are intentionally
 * absent: MusikKu treats those as distinct recordings in its existing matcher.
 */
private fun Song.versionKey(): SongVersionKey? {
    val artists = QueueBuilder.artistSet(artist)
    if (artists.isEmpty()) return null

    val rawTitle = title.trim()
    val bracketed = BRACKETED_VERSION_SUFFIX.containsMatchIn(rawTitle)
    val titleWithoutBracketed = BRACKETED_VERSION_SUFFIX.replace(rawTitle, "")
    val dashed = !bracketed && DASH_VERSION_SUFFIX.containsMatchIn(rawTitle)
    val baseTitle = if (bracketed) {
        titleWithoutBracketed
    } else if (dashed) {
        DASH_VERSION_SUFFIX.replace(rawTitle, "")
    } else {
        rawTitle
    }
    val normalized = QueueBuilder.normalisedTitle(baseTitle)
    if (normalized.isBlank()) return null

    return SongVersionKey(
        artists = artists,
        title = normalized,
        hasKnownVersionSuffix = bracketed || dashed,
    )
}

private fun sameVersionGroup(a: SongVersionKey, b: SongVersionKey): Boolean =
    a.title == b.title && a.artists.any { it in b.artists }

/**
 * Filters only incoming suggestions. Existing queue entries are never removed,
 * reordered or replaced; a later preferred result may replace an earlier
 * recommendation in the same group while retaining that group's position.
 */
internal fun groupAutoplayVersions(existing: List<Song>, candidates: List<Song>): List<Song> {
    val queued = existing.mapNotNull(Song::versionKey)
    val selected = mutableListOf<Pair<Song, SongVersionKey?>>()

    fun preference(song: Song, key: SongVersionKey): List<Int> = listOf(
        if (song.isVideo) 1 else 0,
        if (key.hasKnownVersionSuffix) 1 else 0,
        song.title.length,
    )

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
            if (oldKey != null && compareValuesBy(
                    preference(song, key),
                    preference(oldSong, oldKey),
                    { it[0] },
                    { it[1] },
                    { it[2] },
                ) < 0
            ) {
                selected[existingIndex] = song to key
            }
        } else {
            selected += song to key
        }
    }

    return selected.map { it.first }
}
