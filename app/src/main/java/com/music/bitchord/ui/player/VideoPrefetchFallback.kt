package com.music.bitchord.ui.player

import kotlinx.coroutines.CancellationException

/**
 * A speculative lookup must never make the visible playback path less reliable.
 * When prefetch fails, retry through the ordinary resolver instead of treating
 * the video as unavailable. Cancellation still belongs to the caller.
 */
internal suspend fun <T> awaitPrefetchOrResolve(
    awaitPrefetch: suspend () -> T,
    resolveAgain: suspend () -> T,
): T = try {
    awaitPrefetch()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    resolveAgain()
}

/**
 * The hidden video player is warmed only for the selected video, while the
 * app is visible and no picture surface already owns the single decoder.
 */
internal fun shouldPrewarmVideoPlayer(
    isVideo: Boolean,
    preferMusicOnly: Boolean,
    appForeground: Boolean,
    hasVisibleSurface: Boolean,
): Boolean = isVideo && !preferMusicOnly && appForeground && !hasVisibleSurface
