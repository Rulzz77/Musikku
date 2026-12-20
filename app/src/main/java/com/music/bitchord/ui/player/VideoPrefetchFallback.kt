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
