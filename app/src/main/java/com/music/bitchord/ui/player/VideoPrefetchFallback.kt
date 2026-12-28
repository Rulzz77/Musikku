package com.music.bitchord.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * A speculative lookup must never make the visible playback path less reliable.
 * When prefetch fails, retry through the ordinary resolver instead of treating
 * the video as unavailable. Cancellation still belongs to the caller.
 */
internal suspend fun <T> awaitPrefetchOrResolve(
    awaitPrefetch: suspend () -> T,
    resolveAgain: suspend () -> T,
    prefetchWaitTimeoutMs: Long = 1_500L,
): T = try {
    withTimeout(prefetchWaitTimeoutMs) { awaitPrefetch() }
} catch (_: TimeoutCancellationException) {
    // Once the surface is visible, a stale speculative lookup must not keep
    // the spinner up. The caller cancels that task before running normal resolve.
    resolveAgain()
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
    deviceAllowsVideo: Boolean = true,
): Boolean = isVideo && !preferMusicOnly && appForeground && !hasVisibleSurface && deviceAllowsVideo
