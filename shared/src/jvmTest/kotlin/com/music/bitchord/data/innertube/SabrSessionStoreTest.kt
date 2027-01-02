package com.music.bitchord.data.innertube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SabrSessionStoreTest {

    @Test
    fun `keeps multiple bootstraps for the same video independently addressable`() {
        val sessions = SabrSessionStore<String>(4)
        sessions.put("same-video", "session-1", "first")
        sessions.put("same-video", "session-2", "second")

        assertEquals("first", sessions.get("same-video", "session-1"))
        assertEquals("second", sessions.get("same-video", "session-2"))
        assertEquals(2, sessions.size)
    }

    @Test
    fun `removing a failed older session preserves the newer bootstrap`() {
        val sessions = SabrSessionStore<String>(4)
        sessions.put("same-video", "session-1", "first")
        sessions.put("same-video", "session-2", "second")

        assertEquals("first", sessions.remove("same-video", "session-1"))
        assertNull(sessions.get("same-video", "session-1"))
        assertEquals("second", sessions.get("same-video", "session-2"))
    }

    @Test
    fun `reads refresh the session before least recently used eviction`() {
        val sessions = SabrSessionStore<String>(2)
        sessions.put("first-video", "session-1", "first")
        sessions.put("second-video", "session-2", "second")

        assertEquals("first", sessions.get("first-video", "session-1"))
        sessions.put("third-video", "session-3", "third")

        assertEquals("first", sessions.get("first-video", "session-1"))
        assertNull(sessions.get("second-video", "session-2"))
        assertEquals("third", sessions.get("third-video", "session-3"))
        assertEquals(2, sessions.size)
    }

    @Test
    fun `clear removes every retained bootstrap`() {
        val sessions = SabrSessionStore<String>(2)
        sessions.put("video", "session-1", "first")
        sessions.put("video", "session-2", "second")

        sessions.clear()

        assertEquals(0, sessions.size)
        assertFalse(sessions.remove("video", "session-1") != null)
        assertTrue(sessions.get("video", "session-2") == null)
    }
}
