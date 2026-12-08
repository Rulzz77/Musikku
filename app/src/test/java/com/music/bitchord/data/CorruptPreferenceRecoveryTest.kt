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
    fun `rotation stores the first unreadable payload in the active marker`() {
        assertEquals(
            CorruptRecoveryRotation(previousSnapshot = null, currentSnapshot = "first-bad"),
            planCorruptRecoveryRotation(existingSnapshot = null, currentSnapshot = "first-bad"),
        )
    }

    @Test
    fun `rotation does not rewrite an identical active recovery payload`() {
        assertEquals(
            CorruptRecoveryRotation(previousSnapshot = null, currentSnapshot = null),
            planCorruptRecoveryRotation(existingSnapshot = "same-bad", currentSnapshot = "same-bad"),
        )
    }

    @Test
    fun `rotation preserves an older active payload before recording a new damaged revision`() {
        assertEquals(
            CorruptRecoveryRotation(previousSnapshot = "older-bad", currentSnapshot = "newer-bad"),
            planCorruptRecoveryRotation(existingSnapshot = "older-bad", currentSnapshot = "newer-bad"),
        )
    }

    @Test
    fun `does not overwrite any of the bounded recovery snapshots`() {
        val existing = (1..5).associate { "playlists_json.recovery.$it" to "payload-$it" }
        assertNull(findCorruptPreferenceRecoveryKey(existing, "playlists_json", "new-payload"))
    }
}
