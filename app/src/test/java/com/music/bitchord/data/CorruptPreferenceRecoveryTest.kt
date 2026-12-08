package com.music.bitchord.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CorruptPreferenceRecoveryTest {

    @Test
    fun `uses first free recovery slot`() {
        val existing = mapOf("playlists_json.recovery.1" to "{broken}")
        assertEquals(
            "playlists_json.recovery.2",
            findCorruptPreferenceRecoveryKey(existing, "playlists_json", "{different}"),
        )
    }

    @Test
    fun `reuses the slot containing the same damaged payload`() {
        val existing = mapOf("playlists_json.recovery.1" to "{broken}")
        assertEquals(
            "playlists_json.recovery.1",
            findCorruptPreferenceRecoveryKey(existing, "playlists_json", "{broken}"),
        )
    }

    @Test
    fun `does not overwrite any of the bounded recovery snapshots`() {
        val existing = (1..5).associate { "playlists_json.recovery.$it" to "payload-$it" }
        assertNull(findCorruptPreferenceRecoveryKey(existing, "playlists_json", "new-payload"))
    }
}
