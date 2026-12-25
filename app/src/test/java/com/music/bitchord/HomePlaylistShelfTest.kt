package com.music.bitchord

import com.music.bitchord.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Test

class HomePlaylistShelfTest {
    private fun item(id: String?, title: String = id ?: "Local playlist") =
        ShelfItem(title, "", null, null, id)

    @Test
    fun combinesAccountSpotifyAndDevicePlaylistsWithoutDuplicateBrowseIds() {
        val account = listOf(item("account-1"), item("shared-id", "Account copy"))
        val imported = listOf(item("spotify-1"), item("shared-id", "Imported copy"))
        val device = listOf(item("device-1"))
        val result = homePlaylistShelfItems(
            accountItems = account,
            importedItems = imported,
            deviceItems = device,
            folderedBrowseIds = emptySet(),
            pinnedBrowseIds = emptyList(),
        )
        assertEquals(
            listOf("account-1", "shared-id", "spotify-1", "device-1"),
            result.map { it.browseId },
        )
        assertEquals("Account copy", result[1].title)
    }

    @Test
    fun excludesFolderedPlaylistsButKeepsEntriesWithoutBrowseIds() {
        val result = homePlaylistShelfItems(
            accountItems = listOf(item("foldered"), item("account")),
            importedItems = listOf(item("spotify")),
            deviceItems = listOf(item(null, "Local file playlist")),
            folderedBrowseIds = setOf("foldered"),
            pinnedBrowseIds = emptyList(),
        )
        assertEquals(listOf("account", "spotify", null), result.map { it.browseId })
    }

    @Test
    fun pinnedAccountPlaylistsLeadTheCombinedShelfInPinOrder() {
        val result = homePlaylistShelfItems(
            accountItems = listOf(item("account-a"), item("account-b")),
            importedItems = listOf(item("spotify")),
            deviceItems = listOf(item("device")),
            folderedBrowseIds = emptySet(),
            pinnedBrowseIds = listOf("account-b", "account-a"),
        )
        assertEquals(
            listOf("account-b", "account-a", "spotify", "device"),
            result.map { it.browseId },
        )
    }
}
