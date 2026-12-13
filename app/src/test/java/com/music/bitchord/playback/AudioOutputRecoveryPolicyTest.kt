package com.music.bitchord.playback

import androidx.media3.common.PlaybackException
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class AudioOutputRecoveryPolicyTest {
    private var now = 1_000L
    private val policy = AudioOutputRecoveryPolicy { now }

    @Test
    fun firstOutputFailureRequestsOnePlayerRebuild() {
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
    }

    @Test
    fun repeatedOutputFailurePausesInsteadOfLoopingRebuilds() {
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
        now += 1_000L
        assertEquals(AudioOutputRecoveryPolicy.Step.PAUSE, policy.next("track-a"))
        now += 1_000L
        assertEquals(AudioOutputRecoveryPolicy.Step.PAUSE, policy.next("track-a"))
    }

    @Test
    fun aDifferentTrackGetsASeparateRecoveryBudget() {
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-b"))
    }

    @Test
    fun aQuietPeriodAllowsOneNewRebuildAttempt() {
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
        now += AudioOutputRecoveryPolicy.QUIET_MS + 1L
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
    }

    @Test
    fun resetClearsThePreviousFailureBudget() {
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
        assertEquals(AudioOutputRecoveryPolicy.Step.PAUSE, policy.next("track-a"))
        policy.reset()
        assertEquals(AudioOutputRecoveryPolicy.Step.REBUILD_PLAYERS, policy.next("track-a"))
    }

    @Test
    fun onlyAudioTrackErrorsAreClassifiedAsOutputErrors() {
        assertTrue(
            AudioOutputRecoveryPolicy.isOutputError(
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            ),
        )
        assertTrue(
            AudioOutputRecoveryPolicy.isOutputError(
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            ),
        )
        assertFalse(
            AudioOutputRecoveryPolicy.isOutputError(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ),
        )
        assertFalse(
            AudioOutputRecoveryPolicy.isOutputError(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            ),
        )
    }
}
