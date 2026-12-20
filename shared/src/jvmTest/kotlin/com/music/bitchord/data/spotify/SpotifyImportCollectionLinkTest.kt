package com.music.bitchord.data.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyImportCollectionLinkTest {

    private val playlistId = "37i9dQZF1DXbTxeAdrVG2l"
    private val albumId = "4m2880jivSbbyEGAKfITCa"

    @Test
    fun extractsPlaylistLinksIncludingLocalizedPathsAndQueryParameters() {
        assertEquals(
            SpotifyImportCollectionRef(SpotifyImportCollectionType.PLAYLIST, playlistId),
            SpotifyImporter.extractCollectionRef(
                "https://open.spotify.com/intl-id/playlist/$playlistId?si=abc123",
            ),
        )
        assertEquals(
            SpotifyImportCollectionRef(SpotifyImportCollectionType.PLAYLIST, playlistId),
            SpotifyImporter.extractCollectionRef("https://spotify.com/playlist/$playlistId"),
        )
    }

    @Test
    fun extractsAlbumLinksAndSpotifyUris() {
        assertEquals(
            SpotifyImportCollectionRef(SpotifyImportCollectionType.ALBUM, albumId),
            SpotifyImporter.extractCollectionRef(
                "https://open.spotify.com/intl-id/album/$albumId?si=abc123",
            ),
        )
        assertEquals(
            SpotifyImportCollectionRef(SpotifyImportCollectionType.ALBUM, albumId),
            SpotifyImporter.extractCollectionRef("spotify:album:$albumId"),
        )
    }

    @Test
    fun extractsPlaylistSpotifyUrisAndKeepsPlaylistCompatibilityHelper() {
        assertEquals(
            SpotifyImportCollectionRef(SpotifyImportCollectionType.PLAYLIST, playlistId),
            SpotifyImporter.extractCollectionRef("spotify:playlist:$playlistId"),
        )
        assertEquals(playlistId, SpotifyImporter.extractPlaylistId("spotify:playlist:$playlistId"))
        assertNull(SpotifyImporter.extractPlaylistId("spotify:album:$albumId"))
    }

    @Test
    fun rejectsTrackLinksUnsupportedHostsAndMalformedCollectionIds() {
        assertNull(SpotifyImporter.extractCollectionRef("spotify:track:$albumId"))
        assertNull(SpotifyImporter.extractCollectionRef("https://example.com/album/$albumId"))
        assertNull(SpotifyImporter.extractCollectionRef("https://open.spotify.com/album/short"))
        assertNull(SpotifyImporter.extractCollectionRef(""))

        assertTrue(
            SpotifyImporter.extractCollectionRef("https://open.spotify.com/playlist/$playlistId") != null,
        )
    }
}
