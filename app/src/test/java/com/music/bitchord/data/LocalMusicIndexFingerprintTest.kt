package com.music.bitchord.data

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalMusicIndexFingerprintTest {

    @Test
    fun sameMediaRowsProduceStableFingerprint() {
        val first = fingerprint(listOf(1L to 10L, 2L to 20L, 3L to 30L))
        val second = fingerprint(listOf(1L to 10L, 2L to 20L, 3L to 30L))
        assertEquals(first, second)
    }

    @Test
    fun changedRowIdOrModificationTimeInvalidatesFingerprint() {
        val original = fingerprint(listOf(1L to 10L, 2L to 20L))
        assertNotEquals(original, fingerprint(listOf(1L to 10L, 3L to 20L)))
        assertNotEquals(original, fingerprint(listOf(1L to 10L, 2L to 21L)))
        assertNotEquals(original, fingerprint(listOf(1L to 10L)))
    }

    private fun fingerprint(rows: List<Pair<Long, Long>>): Long {
        var value = LocalMusicIndexFingerprint.start()
        rows.forEach { (id, modified) ->
            value = LocalMusicIndexFingerprint.add(value, id, modified)
        }
        return LocalMusicIndexFingerprint.finish(value, rows.size.toLong())
    }
}
