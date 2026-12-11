package com.music.bitchord.data.canvas

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CanvasArtworkMatchTest {

    @Test
    fun matchesAppleSingleReleaseAgainstYoutubeAlbumName() {
        val artwork = CanvasArtwork(
            url = "https://example.invalid/canvas.mp4",
            title = "Iqro'",
            artist = "Raim Laode",
            album = "Iqro' - Single",
        )

        assertTrue(artwork.matches("iqro'", "Raim Laode", "iqro'"))
    }

    @Test
    fun matchesEpSuffixWithoutRelaxingAlbumIdentity() {
        val artwork = CanvasArtwork(
            url = "https://example.invalid/canvas.mp4",
            title = "Tarian Terakhir",
            artist = "Mercusuar",
            album = "Tarian Terakhir - EP",
        )

        assertTrue(artwork.matches("Tarian Terakhir", "Mercusuar", "Tarian Terakhir"))
        assertFalse(artwork.matches("Tarian Terakhir", "Mercusuar", "Album Lain"))
    }

    @Test
    fun albumNormalizationIgnoresOnlyTrailingReleaseTypeSuffixes() {
        assertEquals("iqro", "Iqro' - Single".normalizeAlbumForMatch())
        assertEquals("tarian terakhir", "Tarian Terakhir - EP".normalizeAlbumForMatch())
        assertEquals("album lain", "Album Lain".normalizeAlbumForMatch())
    }

    @Test
    fun stillRejectsDifferentTitleOrArtist() {
        val artwork = CanvasArtwork(
            url = "https://example.invalid/canvas.mp4",
            title = "Iqro'",
            artist = "Raim Laode",
            album = "Iqro' - Single",
        )

        assertFalse(artwork.matches("Komang", "Raim Laode", "Iqro'"))
        assertFalse(artwork.matches("Iqro'", "Artis Lain", "Iqro'"))
    }
}
