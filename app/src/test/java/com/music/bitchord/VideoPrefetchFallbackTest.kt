package com.music.bitchord

import com.music.bitchord.ui.player.awaitPrefetchOrResolve
import com.music.bitchord.ui.player.shouldPrewarmVideoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPrefetchFallbackTest {

    @Test
    fun `successful prefetch is reused without a second resolve`() = runBlocking {
        var fallbackCalled = false

        val result = awaitPrefetchOrResolve(
            awaitPrefetch = { "prefetched-stream" },
            resolveAgain = {
                fallbackCalled = true
                "fresh-stream"
            },
        )

        assertEquals("prefetched-stream", result)
        assertFalse(fallbackCalled)
    }

    @Test
    fun `failed prefetch retries through the normal resolver`() = runBlocking {
        val result = awaitPrefetchOrResolve(
            awaitPrefetch = { throw IllegalStateException("temporary network error") },
            resolveAgain = { "fresh-stream" },
        )

        assertEquals("fresh-stream", result)
    }

    @Test
    fun `cancellation of the prefetch propagates without triggering another request`() = runBlocking {
        val cancelled = CancellationException("caller left the screen")
        var fallbackCalled = false

        try {
            awaitPrefetchOrResolve(
                awaitPrefetch = { throw cancelled },
                resolveAgain = {
                    fallbackCalled = true
                    "fresh-stream"
                },
            )
            throw AssertionError("Expected cancellation to propagate")
        } catch (_: CancellationException) {
            // Coroutine cancellation may be rethrown with a recovered exception instance.
            // The contract is that cancellation propagates and fallback is not requested.
        }

        assertFalse(fallbackCalled)
    }
    @Test
    fun `prewarm only runs for foreground video without visible surface`() {
        assertTrue(
            shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = false,
                appForeground = true,
                hasVisibleSurface = false,
            ),
        )
        assertFalse(shouldPrewarmVideoPlayer(false, false, true, false))
        assertFalse(shouldPrewarmVideoPlayer(true, true, true, false))
        assertFalse(shouldPrewarmVideoPlayer(true, false, false, false))
        assertFalse(shouldPrewarmVideoPlayer(true, false, true, true))
        assertFalse(shouldPrewarmVideoPlayer(true, false, true, false, deviceAllowsVideo = false))
    }

    @Test
    fun `slow prefetch does not hold the visible player indefinitely`() = runBlocking {
        var fallbackCalled = false
        val result = awaitPrefetchOrResolve(
            awaitPrefetch = {
                delay(100)
                "late-stream"
            },
            resolveAgain = {
                fallbackCalled = true
                "visible-player-stream"
            },
            prefetchWaitTimeoutMs = 10,
        )

        assertEquals("visible-player-stream", result)
        assertTrue(fallbackCalled)
    }

    @Test
    fun `parent timeout cancellation does not trigger another resolve`() = runBlocking {
        var fallbackCalled = false
        try {
            kotlinx.coroutines.withTimeout(10) {
                awaitPrefetchOrResolve(
                    awaitPrefetch = { delay(100); "late-stream" },
                    resolveAgain = {
                        fallbackCalled = true
                        "fresh-stream"
                    },
                    prefetchWaitTimeoutMs = 1_000,
                )
            }
            throw AssertionError("Expected parent timeout to cancel prefetch")
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            // Expected: caller cancellation is not the speculative timeout.
        }
        assertFalse(fallbackCalled)
    }

}
