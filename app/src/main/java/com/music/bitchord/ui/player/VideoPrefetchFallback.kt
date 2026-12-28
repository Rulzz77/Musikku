package com.music.bitchord.ui.player

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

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
): T = coroutineScope {
    val prefetch = async { awaitPrefetch() }
    val prefetched = try {
        select<PrefetchValue<T>?> {
            prefetch.onAwait { PrefetchValue(it) }
            onTimeout(prefetchWaitTimeoutMs) { null }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        // Do not turn cancellation from the caller or the prefetch into a retry.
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
