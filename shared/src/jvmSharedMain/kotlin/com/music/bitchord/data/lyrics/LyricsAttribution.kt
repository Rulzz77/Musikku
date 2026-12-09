package com.music.bitchord.data.lyrics

/** A contributor credited by a lyrics provider, linked to their own profile. */
data class LyricsContributor(
    val name: String,
    val url: String,
)

/**
 * Attribution that must travel with lyrics from sources that require it.
 *
 * It is kept separate from the timed lines so it can be rendered once at the
 * end of the lyric scroll, without mixing credits into the text or timings.
 */
data class LyricsAttribution(
    val providerName: String,
    val uploader: LyricsContributor? = null,
    val maker: LyricsContributor? = null,
)
