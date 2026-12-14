package com.music.bitchord.playback.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class TrackAnalysisResultCacheTest {

    @Test
    fun `least recently used result is evicted when cache is full`() {
        val cache = TrackAnalysisResultCache(maxEntries = 2)
        val first = analysis("first", 100.0)
        val second = analysis("second", 110.0)
        val third = analysis("third", 120.0)

        cache["first"] = first
        cache["second"] = second
        assertEquals(first, cache["first"]) // Refresh first's recency.
        cache["third"] = third

        assertNull(cache["second"])
        assertEquals(first, cache["first"])
        assertEquals(third, cache["third"])
        assertEquals(2, cache.size())
    }

    @Test
    fun `pinned results survive trimming until the owner releases them`() {
        var pinned = setOf("active")
        val cache = TrackAnalysisResultCache(maxEntries = 1, isPinned = { it in pinned })
        val active = analysis("active", 100.0)

        cache["active"] = active
        cache["older"] = analysis("older", 110.0)

        assertNotNull(cache["active"])
        assertNull(cache["older"])
        assertEquals(1, cache.size())

        pinned = emptySet()
        cache["newer"] = analysis("newer", 120.0)

        assertNull(cache["active"])
        assertNotNull(cache["newer"])
        assertEquals(1, cache.size())
    }

    @Test
    fun `eviction callback can release provisional bookkeeping`() {
        val evicted = mutableListOf<String>()
        val cache = TrackAnalysisResultCache(maxEntries = 1, onEvicted = { key ->
            evicted.add(key)
            Unit
        })

        cache["first"] = analysis("first", 100.0)
        cache["second"] = analysis("second", 110.0)

        assertEquals(listOf("first"), evicted)
        assertNull(cache["first"])
        assertNotNull(cache["second"])
    }

    @Test
    fun `putIfAbsent does not replace a previously analysed track`() {
        val cache = TrackAnalysisResultCache(maxEntries = 2)
        val original = analysis("song", 100.0)

        assertNull(cache.putIfAbsent("song", original))
        assertEquals(original, cache.putIfAbsent("song", analysis("song", 125.0)))
        assertEquals(original, cache["song"])
    }

    private fun analysis(trackId: String, bpm: Double) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = trackId,
        bpm = bpm,
    )
}
