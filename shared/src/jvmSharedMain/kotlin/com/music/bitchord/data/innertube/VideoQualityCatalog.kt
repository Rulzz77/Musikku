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
    val heights = candidates.asSequence()
        .map(heightOf)
        .filter { it > 0 }
        .distinct()
        .sortedDescending()
        .toList()
    val withinCap = candidates.filter { heightOf(it) in 1..maxHeight }
    return VideoQualityCatalog(
        candidatesWithinCap = withinCap,
        availableHeights = heights,
    )
}
