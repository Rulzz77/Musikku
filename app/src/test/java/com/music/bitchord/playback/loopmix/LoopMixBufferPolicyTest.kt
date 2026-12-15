package com.music.bitchord.playback.loopmix

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopMixBufferPolicyTest {

    @Test
    fun acceptsAPlayingReadyStreamBufferedPastTheHandover() {
        assertTrue(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = true,
                playerIsPlaying = true,
                bufferedPositionMs = 44_000L,
                handoverPositionMs = 42_000L,
                safetyMarginMs = 1_500L,
            ),
        )
    }

    @Test
    fun rejectsAStreamWhoseBufferStopsBeforeTheSafetyMargin() {
        assertFalse(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = true,
                playerIsPlaying = true,
                bufferedPositionMs = 43_499L,
                handoverPositionMs = 42_000L,
                safetyMarginMs = 1_500L,
            ),
        )
    }

    @Test
    fun rejectsAReadyButNotPlayingPlayer() {
        assertFalse(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = true,
                playerIsPlaying = false,
                bufferedPositionMs = 50_000L,
                handoverPositionMs = 42_000L,
                safetyMarginMs = 1_500L,
            ),
        )
    }

    @Test
    fun rejectsBufferingEvenWhenTheReportedBufferIsLongEnough() {
        assertFalse(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = false,
                playerIsPlaying = false,
                bufferedPositionMs = 50_000L,
                handoverPositionMs = 42_000L,
                safetyMarginMs = 1_500L,
            ),
        )
    }

    @Test
    fun rejectsUnsetBufferPositionsAndOverflow() {
        assertFalse(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = true,
                playerIsPlaying = true,
                bufferedPositionMs = Long.MIN_VALUE + 1L,
                handoverPositionMs = 42_000L,
                safetyMarginMs = 1_500L,
            ),
        )
        assertFalse(
            LoopMixBufferPolicy.hasBufferForHandover(
                playbackStateReady = true,
                playerIsPlaying = true,
                bufferedPositionMs = Long.MAX_VALUE,
                handoverPositionMs = Long.MAX_VALUE,
                safetyMarginMs = 1L,
            ),
        )
    }
}
