package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCacheKeyIndexTest {
    @Test
    fun `plain key keeps the complete track identity`() {
        assertEquals("dQw4w9WgXcQ", cacheKeyBaseForIndex("dQw4w9WgXcQ"))
    }

    @Test
    fun `rendition key maps back to the stable track identity`() {
        assertEquals("dQw4w9WgXcQ", cacheKeyBaseForIndex("dQw4w9WgXcQ#alt-noatmos"))
        assertEquals("dQw4w9WgXcQ", cacheKeyBaseForIndex("dQw4w9WgXcQ#hifi"))
    }

    @Test
    fun `source track key keeps source and track boundaries`() {
        assertEquals("jiosaavn|track-123", cacheKeyBaseForIndex("jiosaavn|track-123#stereo"))
    }

    @Test
    fun `prefix collisions do not merge distinct track ids`() {
        assertEquals("track-1234", cacheKeyBaseForIndex("track-1234#alt"))
        assertEquals("track-123", cacheKeyBaseForIndex("track-123#alt"))
    }
}
