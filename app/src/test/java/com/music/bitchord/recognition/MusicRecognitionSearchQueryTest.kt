package com.music.bitchord.recognition

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicRecognitionSearchQueryTest {
    @Test
    fun combinesRecognizedTitleAndArtistForMusicKuSearch() {
        assertEquals(
            "Hati-Hati di Jalan Tulus",
            recognitionSearchQuery("Hati-Hati di Jalan", "Tulus"),
        )
    }

    @Test
    fun trimsWhitespaceAndIgnoresBlankArtist() {
        assertEquals("Komang", recognitionSearchQuery("  Komang  ", "  "))
    }
}
