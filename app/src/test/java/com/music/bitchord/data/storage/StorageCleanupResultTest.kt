package com.music.bitchord.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageCleanupResultTest {

    @Test
    fun cleanupContinuesAfterAnEntryInUseFailsToDelete() {
        val removedResources = mutableListOf<String>()

        val result = clearStorageResources(listOf("currently-playing", "old-track", "another-track")) { key ->
            if (key == "currently-playing") {
                throw IllegalStateException("Cache entry is locked by playback")
            }
            removedResources += key
        }

        assertEquals(3, result.attempted)
        assertEquals(2, result.removed)
        assertEquals(1, result.failed)
        assertFalse(result.isComplete)
        assertEquals(listOf("old-track", "another-track"), removedResources)
    }

    @Test
    fun cleanupWithNoEntriesIsACompleteNoOp() {
        val result = clearStorageResources(emptyList<String>()) {
            throw AssertionError("No resource should be removed")
        }

        assertEquals(0, result.attempted)
        assertEquals(0, result.removed)
        assertEquals(0, result.failed)
        assertTrue(result.isComplete)
    }

    @Test
    fun cleanupReportsFullSuccessWhenEveryEntryIsRemoved() {
        val removedResources = mutableListOf<String>()

        val result = clearStorageResources(listOf("one", "two")) { removedResources += it }

        assertEquals(2, result.attempted)
        assertEquals(2, result.removed)
        assertEquals(0, result.failed)
        assertTrue(result.isComplete)
        assertEquals(listOf("one", "two"), removedResources)
    }
}
