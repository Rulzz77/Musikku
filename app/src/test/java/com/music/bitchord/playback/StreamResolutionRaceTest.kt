package com.music.bitchord.playback

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamResolutionRaceTest {

    @Test
    fun fasterModuleStartsPlaybackWithoutWaitingForSlowYouTube() = runTest {
        val module = async {
            delay(800)
            "module-stream"
        }
        val youtube = async {
            delay(90_000)
            Result.success("youtube-stream")
        }

        assertEquals("module-stream", StreamResolutionRace.firstPlayable(module, youtube))
        assertTrue("The unused YouTube lookup should remain available to the caller", youtube.isActive)
        youtube.cancelAndJoin()
    }

    @Test
    fun fastYouTubeFallbackStartsPlaybackWhileModuleIsStillSlow() = runTest {
        val module = async {
            delay(60_000)
            "module-stream"
        }
        val youtube = async {
            delay(2_000)
            Result.success("youtube-stream")
        }

        assertNull(StreamResolutionRace.firstPlayable(module, youtube))
        assertTrue("The late module lookup must remain active for a possible quality upgrade", module.isActive)
        module.cancelAndJoin()
    }

    @Test
    fun failedYouTubeFallbackDoesNotHideSlowModuleThatCanStillServeTrack() = runTest {
        val module = async {
            delay(45_000)
            "module-stream"
        }
        val youtube = async {
            Result.failure<String>(IOException("temporary connection failure"))
        }

        assertEquals("module-stream", StreamResolutionRace.firstPlayable(module, youtube))
    }

    @Test
    fun quickModuleMissLeavesYouTubeFallbackAvailable() = runTest {
        val module = async<String?> {
            delay(100)
            null
        }
        val youtube = async {
            delay(500)
            Result.success("youtube-stream")
        }

        assertNull(StreamResolutionRace.firstPlayable(module, youtube))
        assertEquals("youtube-stream", youtube.await().getOrThrow())
    }
}
