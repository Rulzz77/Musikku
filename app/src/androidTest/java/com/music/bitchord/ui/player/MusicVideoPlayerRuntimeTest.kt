package com.music.bitchord.ui.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side smoke tests for the exact video-player configuration MusikKu
 * ships. These tests do not contact YouTube or require a signed-in account.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class MusicVideoPlayerRuntimeTest {

    @Test
    fun productionVideoPlayerStartsMutedAndWithoutAnAudioTrack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = MusicVideoPlayerFactory.create(context)
        try {
            assertEquals("The picture player must never output sound", 0f, player.volume)
            assertTrue(
                "The picture player must not select a second audio track",
                C.TRACK_TYPE_AUDIO in player.trackSelectionParameters.disabledTrackTypes,
            )
        } finally {
            player.release()
        }
    }

    @Test
    fun prewarmPolicyRespectsAudioOnlyAndVisibility() {
        assertTrue(
            shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = false,
                appForeground = true,
                hasVisibleSurface = false,
                deviceAllowsVideo = true,
            ),
        )
        assertFalse(
            shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = true,
                appForeground = true,
                hasVisibleSurface = false,
                deviceAllowsVideo = true,
            ),
        )
        assertFalse(
            shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = false,
                appForeground = false,
                hasVisibleSurface = false,
                deviceAllowsVideo = true,
            ),
        )
        assertFalse(
            shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = false,
                appForeground = true,
                hasVisibleSurface = true,
                deviceAllowsVideo = true,
            ),
        )
    }
}
