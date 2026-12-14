package com.music.bitchord

import com.music.bitchord.data.stats.SmartPlaylistItem
import com.music.bitchord.ui.screens.visibleLibrarySmartPlaylistItems
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySmartPlaylistVisibilityTest {
    @Test
    fun libraryHidesOnlyTheBuiltInRecentlyPlayedCard() {
        val mostPlayed = SmartPlaylistItem("most_played", "Most played", emptyList())
        val recentlyPlayed = SmartPlaylistItem("recently_played", "Recently played", emptyList())
        val custom = SmartPlaylistItem("custom:my-mix", "My mix", emptyList())

        assertEquals(
            listOf(mostPlayed, custom),
            visibleLibrarySmartPlaylistItems(listOf(mostPlayed, recentlyPlayed, custom)),
        )
    }
}
