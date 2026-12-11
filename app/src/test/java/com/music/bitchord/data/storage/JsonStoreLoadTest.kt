package com.music.bitchord.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonStoreLoadTest {
    @Test
    fun `missing store starts empty and writable`() {
        val result = decodeJsonStore(raw = null, emptyValue = emptyList<String>()) { it.split(",") }

        assertEquals(emptyList<String>(), result.value)
        assertFalse(result.isReadOnly)
        assertEquals(null, result.unreadableRaw)
    }

    @Test
    fun `valid store decodes without quarantine`() {
        val result = decodeJsonStore(raw = "one,two", emptyValue = emptyList<String>()) { it.split(",") }

        assertEquals(listOf("one", "two"), result.value)
        assertFalse(result.isReadOnly)
        assertEquals(null, result.unreadableRaw)
    }

    @Test
    fun `invalid store preserves the exact raw payload and becomes read only`() {
        val corrupt = """{"partially":"written","keep":"every byte"}"""
        val result = decodeJsonStore(raw = corrupt, emptyValue = emptyList<String>()) {
            error("cannot decode")
        }

        assertEquals(emptyList<String>(), result.value)
        assertTrue(result.isReadOnly)
        assertEquals(corrupt, result.unreadableRaw)
    }
}
