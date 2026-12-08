package com.music.bitchord.data.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupStoreSafetyTest {

    @Test
    fun `allows export when every store is readable`() {
        assertNull(backupStoreSafetyMessage(BackupStoreAction.EXPORT, emptyList()))
    }

    @Test
    fun `blocks export when a local collection was not readable`() {
        val message = backupStoreSafetyMessage(
            BackupStoreAction.EXPORT,
            listOf("Spotify playlists", "device playlists", "Spotify playlists"),
        )

        assertEquals(
            "Cannot export a complete backup because these stores contain unreadable data: " +
                "Spotify playlists, device playlists. Restore them with a Replace backup first.",
            message,
        )
    }

    @Test
    fun `blocks merge rather than silently replacing unreadable local data with an empty collection`() {
        val message = backupStoreSafetyMessage(
            BackupStoreAction.MERGE,
            listOf("Spotify import mappings"),
        )

        assertEquals(
            "Cannot merge while these stores contain unreadable data: Spotify import mappings. " +
                "Choose Replace after confirming the backup contains the data you want to keep.",
            message,
        )
    }
}
