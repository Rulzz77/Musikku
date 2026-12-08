package com.music.bitchord.data.storage

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheClearResultTest {
    @Test
    fun `reports all entries removed when cleanup succeeds`() {
        val attempted = mutableListOf<String>()

        val result = clearCacheEntries(listOf("one", "two")) { attempted += it }

        assertEquals(listOf("one", "two"), attempted)
        assertEquals(CacheClearResult(2, 2, 0), result)
        assertTrue(result.isComplete)
    }

    @Test
    fun `continues after a locked entry and reports partial cleanup`() {
        val attempted = mutableListOf<String>()

        val result = clearCacheEntries(listOf("one", "locked", "three")) { key ->
            attempted += key
            if (key == "locked") throw IOException("entry is still in use")
        }

        assertEquals(listOf("one", "locked", "three"), attempted)
        assertEquals(CacheClearResult(3, 2, 1), result)
        assertTrue(!result.isComplete)
    }

    @Test
    fun `empty cache is a complete cleanup`() {
        val result = clearCacheEntries(emptyList()) { error("no entries should be removed") }

        assertEquals(CacheClearResult(0, 0, 0), result)
        assertTrue(result.isComplete)
    }
}
