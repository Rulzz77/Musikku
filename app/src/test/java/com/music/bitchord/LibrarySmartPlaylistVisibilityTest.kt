package com.music.bitchord

import com.music.bitchord.data.stats.SmartPlaylistItem
import com.music.bitchord.ui.screens.visibleLibrarySmartPlaylistItems
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySmartPlaylistVisibilityTest {
    @Test
    fun libraryShowsOnlyUserCreatedSmartPlaylists() {
        val builtIns = listOf(
            SmartPlaylistItem("most_played", "Most played", emptyList()),
            SmartPlaylistItem("recently_played", "Recently played", emptyList()),
            SmartPlaylistItem("most_listened", "Most listened", emptyList()),
            SmartPlaylistItem("forgotten_tracks", "Forgotten tracks", emptyList()),
        )
        val custom = SmartPlaylistItem("custom:my-mix", "My mix", emptyList())

        assertEquals(
            listOf(custom),
            visibleLibrarySmartPlaylistItems(builtIns + custom),
        )
    }

    @Test
    fun libraryHasNoGeneratedCardsWhenNoCustomRulesExist() {
        val builtIns = listOf(
            SmartPlaylistItem("most_played", "Most played", emptyList()),
            SmartPlaylistItem("recently_played", "Recently played", emptyList()),
            SmartPlaylistItem("most_listened", "Most listened", emptyList()),
            SmartPlaylistItem("forgotten_tracks", "Forgotten tracks", emptyList()),
        )

        assertEquals(emptyList<SmartPlaylistItem>(), visibleLibrarySmartPlaylistItems(builtIns))
    }
}
