package com.music.bitchord.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedLruCacheTest {

    @Test
    fun `evicts only the least recently used entry`() {
        val cache = BoundedLruCache<String, Int>(2)
        cache["first"] = 1
        cache["second"] = 2

        assertEquals(1, cache["first"]) // Make first the most recently used.
        cache["third"] = 3

        assertEquals(1, cache["first"])
        assertNull(cache["second"])
        assertEquals(3, cache["third"])
        assertEquals(2, cache.size)
    }

    @Test
    fun `replacing an entry does not evict another entry`() {
        val cache = BoundedLruCache<String, Int>(2)
        cache["first"] = 1
        cache["second"] = 2

        cache["first"] = 10
        assertEquals(10, cache["first"])
        assertEquals(2, cache["second"])
        assertEquals(2, cache.size)
    }

    @Test
    fun `contains remove and clear keep their expected behaviour`() {
        val cache = BoundedLruCache<String, Int>(2)
        cache["first"] = 1
        cache["second"] = 2

        assertTrue(cache.containsKey("first"))
        assertEquals(2, cache.remove("second"))
        assertFalse(cache.containsKey("second"))
        cache.clear()
        assertEquals(0, cache.size)
    }

    @Test
    fun `can find a cached key without exposing mutable map state`() {
        val cache = BoundedLruCache<String, Int>(3)
        cache["one"] = 1
        cache["two"] = 2

        assertEquals("two", cache.firstKeyMatching { key, value -> key == "two" && value == 2 })
        assertNull(cache.firstKeyMatching { _, value -> value == 99 })
    }
}
