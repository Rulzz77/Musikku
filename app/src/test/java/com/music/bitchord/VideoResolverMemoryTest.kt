package com.music.bitchord

import com.music.bitchord.ui.player.VideoResolverMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoResolverMemoryTest {

    @Test
    fun pictureMissesUseBoundedLeastRecentlyUsedEntries() {
        val memory = VideoResolverMemory(maxRememberedVideos = 2)
        memory.rememberNoPicture("video-a")
        memory.rememberNoPicture("video-b")

        // Looking up A makes it more recently used than B.
        assertTrue(memory.hasNoPicture("video-a"))
        memory.rememberNoPicture("video-c")

        assertTrue(memory.hasNoPicture("video-a"))
        assertFalse(memory.hasNoPicture("video-b"))
        assertTrue(memory.hasNoPicture("video-c"))
    }

    @Test
    fun ageGateMemoryIsBoundedAndCanBeRebuilt() {
        val memory = VideoResolverMemory(maxRememberedVideos = 2)
        memory.rememberAgeGated("video-a")
        memory.rememberAgeGated("video-b")
        assertTrue(memory.isAgeGated("video-a"))

        memory.rememberAgeGated("video-c")

        assertTrue(memory.isAgeGated("video-a"))
        assertFalse(memory.isAgeGated("video-b"))
        assertTrue(memory.isAgeGated("video-c"))
    }

    @Test
    fun refusedProfilesAreCappedAndReturnedAsSnapshots() {
        val memory = VideoResolverMemory(
            maxRememberedVideos = 2,
            maxRefusedClientsPerVideo = 3,
        )

        assertTrue(memory.rememberRefusedClient("video-a", "client-1"))
        assertTrue(memory.rememberRefusedClient("video-a", "client-2"))
        assertTrue(memory.rememberRefusedClient("video-a", "client-3"))
        assertFalse(memory.rememberRefusedClient("video-a", "client-4"))
        assertFalse(memory.rememberRefusedClient("video-a", "client-1"))
        assertEquals(setOf("client-1", "client-2", "client-3"), memory.refusedProfiles("video-a"))
    }

    @Test
    fun explicitQualityRetryClearsRememberedPictureMiss() {
        val memory = VideoResolverMemory()
        memory.rememberNoPicture("video-a")
        assertTrue(memory.hasNoPicture("video-a"))

        memory.forgetNoPicture("video-a")

        assertFalse(memory.hasNoPicture("video-a"))
    }

    @Test
    fun sessionChangeClearsAllSessionDependentDecisions() {
        val memory = VideoResolverMemory()
        memory.rememberNoPicture("video-a")
        memory.rememberAgeGated("video-b")
        memory.rememberRefusedClient("video-c", "client-1")

        memory.clearForSessionChange()

        assertFalse(memory.hasNoPicture("video-a"))
        assertFalse(memory.isAgeGated("video-b"))
        assertTrue(memory.refusedProfiles("video-c").isEmpty())
    }

    @Test
    fun refusedVideoEntriesAreAlsoBounded() {
        val memory = VideoResolverMemory(maxRememberedVideos = 2)
        memory.rememberRefusedClient("video-a", "client-1")
        memory.rememberRefusedClient("video-b", "client-1")
        memory.refusedProfiles("video-a")
        memory.rememberRefusedClient("video-c", "client-1")

        assertEquals(setOf("client-1"), memory.refusedProfiles("video-a"))
        assertTrue(memory.refusedProfiles("video-b").isEmpty())
        assertEquals(setOf("client-1"), memory.refusedProfiles("video-c"))
    }
}
