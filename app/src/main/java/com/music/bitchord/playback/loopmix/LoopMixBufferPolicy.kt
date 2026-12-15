package com.music.bitchord.playback.loopmix

/**
 * Readiness gate for handing the rendered loop mix over to the live incoming
 * ExoPlayer. The renderer has the transition audio in memory; the live player
 * must already have the samples after [handoverPositionMs] buffered before it
 * is allowed to become audible.
 */
internal object LoopMixBufferPolicy {

    fun hasBufferForHandover(
        playbackStateReady: Boolean,
        playerIsPlaying: Boolean,
        bufferedPositionMs: Long,
        handoverPositionMs: Long,
        safetyMarginMs: Long,
    ): Boolean {
        if (!playbackStateReady || !playerIsPlaying) return false
        if (bufferedPositionMs < 0L || handoverPositionMs < 0L || safetyMarginMs < 0L) return false
        if (handoverPositionMs > Long.MAX_VALUE - safetyMarginMs) return false

        return bufferedPositionMs >= handoverPositionMs + safetyMarginMs
    }
}
