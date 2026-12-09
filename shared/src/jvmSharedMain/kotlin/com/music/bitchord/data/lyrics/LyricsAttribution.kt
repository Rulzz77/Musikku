package com.music.bitchord.data.lyrics

/** A contributor credited by a lyrics provider, linked to their profile when available. */
data class LyricsContributor(
    val name: String,
    val url: String? = null,
)

/**
 * Attribution that must travel with lyrics from sources that require it.
 *
 * [providerName] is the API that answered; [originName] is the catalogue named
 * by that API's response. They are distinct for Spicy Lyrics' Apple/Spotify
 * catalogue results.
 */
data class LyricsAttribution(
    val providerName: String,
    val originName: String? = null,
    val uploader: LyricsContributor? = null,
    val maker: LyricsContributor? = null,
    val songwriters: List<String> = emptyList(),
)
