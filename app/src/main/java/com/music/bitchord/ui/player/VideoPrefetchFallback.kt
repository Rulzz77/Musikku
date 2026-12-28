package com.music.bitchord.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A speculative lookup must never make the visible playback path less reliable.
 * When prefetch fails, retry through the ordinary resolver instead of treating
 * the video as unavailable. Cancellation still belongs to the caller.
 */
private data class PrefetchValue<T>(val value: T)

internal suspend fun <T> awaitPrefetchOrResolve(
    awaitPrefetch: suspend () -> T,
    resolveAgain: suspend () -> T,
    prefetchWaitTimeoutMs: Long = 1_500L,
): T {
    // withTimeoutOrNull returns null only when this timeout expires. A parent
    // cancellation still propagates, even when that parent is also a timeout.
    val prefetched = try {
        withTimeoutOrNull(prefetchWaitTimeoutMs) {
            PrefetchValue(awaitPrefetch())
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    return prefetched?.value ?: resolveAgain()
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
