package com.music.bitchord.data.innertube

/**
 * The selectable streams under the active playback ceiling and the complete
 * list of heights offered by the same video.
 *
 * Auto can stay conservative for the current connection without hiding the
 * other qualities from the listener's manual picker.
 */
internal data class VideoQualityCatalog<T>(
    val candidatesWithinCap: List<T>,
    val availableHeights: List<Int>,
)

internal fun <T> catalogVideoQualities(
    candidates: List<T>,
    maxHeight: Int,
    heightOf: (T) -> Int,
): VideoQualityCatalog<T> {
    // Read each stream's height once, then share that snapshot between the
    // picker catalogue and the capped Auto/manual resolution candidates.
    val measured = candidates.map { it to heightOf(it) }
    val heights = measured.asSequence()
        .map { it.second }
        .filter { it > 0 }
        .distinct()
        .sortedDescending()
        .toList()
    val withinCap = measured.asSequence()
        .filter { (_, height) -> height in 1..maxHeight }
        .sortedByDescending { it.second }
        .map { it.first }
        .toList()
    return VideoQualityCatalog(
        candidatesWithinCap = withinCap,
        availableHeights = heights,
    )
}
