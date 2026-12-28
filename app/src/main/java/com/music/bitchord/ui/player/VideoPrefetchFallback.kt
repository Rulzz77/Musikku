package com.music.bitchord.ui.player

import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A speculative lookup must never make the visible playback path less reliable.
 * When prefetch fails, retry through the ordinary resolver instead of treating
 * the video as unavailable. Caller cancellation is always propagated.
 */
private data class PrefetchValue<T>(val value: T)

internal suspend fun <T> awaitPrefetchOrResolve(
    awaitPrefetch: suspend () -> T,
    resolveAgain: suspend () -> T,
    prefetchWaitTimeoutMs: Long = 1_500L,
): T = supervisorScope {
    // Supervision keeps a failed speculative child from cancelling the visible
    // playback path before its failure can be handled as a normal fallback.
    val prefetch = async { awaitPrefetch() }
    val prefetched = try {
        // withTimeoutOrNull distinguishes this speculative wait timeout from
        // cancellation of the caller, which must still propagate.
        withTimeoutOrNull(prefetchWaitTimeoutMs) {
            PrefetchValue(prefetch.await())
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        prefetch.cancel()
        throw cancelled
    } catch (_: Exception) {
        null
    }

    if (prefetched != null) {
        prefetched.value
    } else {
        prefetch.cancel()
        resolveAgain()
    }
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
