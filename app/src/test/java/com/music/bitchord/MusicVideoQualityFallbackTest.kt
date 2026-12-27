package com.music.bitchord

import com.music.bitchord.ui.player.nextMusicVideoFallbackHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicVideoQualityFallbackTest {

    @Test
    fun `1440p or higher retries at 1080p first`() {
        assertEquals(1080, nextMusicVideoFallbackHeight(1440))
        assertEquals(1080, nextMusicVideoFallbackHeight(2160))
    }

    @Test
    fun `1080p retries at 720p`() {
        assertEquals(720, nextMusicVideoFallbackHeight(1080))
    }

    @Test
    fun `720p retries at 480p`() {
        assertEquals(480, nextMusicVideoFallbackHeight(720))
    }

    @Test
    fun `480p retries at 360p`() {
        assertEquals(360, nextMusicVideoFallbackHeight(480))
    }

    @Test
    fun `360p has no lower fallback`() {
        assertNull(nextMusicVideoFallbackHeight(360))
    }

    @Test
    fun `invalid or zero heights do not retry`() {
        assertNull(nextMusicVideoFallbackHeight(0))
        assertNull(nextMusicVideoFallbackHeight(-1))
    }
}
