package com.music.bitchord.ui.player

/**
 * The silent video player's recovery ladder. Each retry is capped one rung
 * lower; the resolver picks the best rendition at or below that ceiling.
 */
internal fun nextMusicVideoFallbackHeight(currentHeight: Int): Int? = when {
    currentHeight > 1080 -> 1080
    currentHeight > 720 -> 720
    currentHeight > 480 -> 480
    currentHeight > 360 -> 360
    else -> null
}
