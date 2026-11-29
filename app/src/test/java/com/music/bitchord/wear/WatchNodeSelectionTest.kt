package com.music.bitchord.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNodeSelectionTest {

    @Test
    fun `keeps the watch that sent the last command while it remains reachable`() {
        assertEquals(
            "watch-b",
            preferredWatchNode(
                nodes = listOf("watch-a" to true, "watch-b" to false),
                currentNode = "watch-b",
            ),
        )
    }

    @Test
    fun `falls back to a nearby watch when the previous sender disconnects`() {
        assertEquals(
            "watch-a",
            preferredWatchNode(
                nodes = listOf("watch-b" to false, "watch-c" to true, "watch-a" to true),
                currentNode = "watch-old",
            ),
        )
    }

    @Test
    fun `chooses a stable node when no watch is nearby`() {
        assertEquals(
            "watch-a",
            preferredWatchNode(
                nodes = listOf("watch-c" to false, "watch-a" to false, "watch-b" to false),
                currentNode = null,
            ),
        )
    }

    @Test
    fun `only the pinned watch owns an active speaker session`() {
        assertTrue(isSpeakerSessionOwner(true, "watch-a", "watch-a"))
        assertFalse(isSpeakerSessionOwner(true, "watch-a", "watch-b"))
        assertFalse(isSpeakerSessionOwner(true, "watch-a", null))
        assertFalse(isSpeakerSessionOwner(true, null, "watch-a"))
        assertFalse(isSpeakerSessionOwner(false, "watch-a", "watch-a"))
    }

    @Test
    fun `returns null when no watch is reachable`() {
        assertNull(preferredWatchNode(emptyList(), currentNode = "watch-old"))
    }
}
