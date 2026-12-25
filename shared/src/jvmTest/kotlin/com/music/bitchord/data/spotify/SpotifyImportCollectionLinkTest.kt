package com.music.bitchord.data.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import java.io.IOException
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

    @Test
    fun retriesRateLimitAndServerFailureWithoutChangingTheCallerPage() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()

        val result = SpotifyImporter.retrySpotifyPathfinderPage(
            waitBeforeRetry = { delays += it },
        ) {
            calls++
            when (calls) {
                1 -> throw SpotifyPathfinderHttpException(429, 2)
                2 -> throw SpotifyPathfinderHttpException(503, null)
                else -> "page-101"
            }
        }

        assertEquals("page-101", result)
        assertEquals(3, calls)
        assertEquals(listOf(2_000L, 1_000L), delays)
    }

    @Test
    fun retriesTransientNetworkErrorsButDoesNotRetryPermanentHttpErrors() = runBlocking {
        var networkCalls = 0
        val networkDelays = mutableListOf<Long>()
        val result = SpotifyImporter.retrySpotifyPathfinderPage(
            waitBeforeRetry = { networkDelays += it },
        ) {
            networkCalls++
            if (networkCalls == 1) throw IOException("temporary connection reset")
            "recovered"
        }
        assertEquals("recovered", result)
        assertEquals(2, networkCalls)
        assertEquals(listOf(500L), networkDelays)

        var permanentCalls = 0
        val failure = runCatching {
            SpotifyImporter.retrySpotifyPathfinderPage(
                waitBeforeRetry = { error("permanent 403 must not wait") },
            ) {
                permanentCalls++
                throw SpotifyPathfinderHttpException(403, null)
            }
        }.exceptionOrNull()

        assertTrue(failure is SpotifyPathfinderHttpException)
        assertEquals(403, (failure as SpotifyPathfinderHttpException).statusCode)
        assertEquals(1, permanentCalls)
    }

    @Test
    fun stopsAfterTwoRetriesWhenPathfinderKeepsFailing() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val failure = runCatching {
            SpotifyImporter.retrySpotifyPathfinderPage(
                waitBeforeRetry = { delays += it },
            ) {
                calls++
                throw SpotifyPathfinderHttpException(500, null)
            }
        }.exceptionOrNull()

        assertTrue(failure is SpotifyPathfinderHttpException)
        assertEquals(3, calls)
        assertEquals(listOf(500L, 1_000L), delays)
    }

}
