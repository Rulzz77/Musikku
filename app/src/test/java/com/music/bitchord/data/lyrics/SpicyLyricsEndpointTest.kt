package com.music.bitchord.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpicyLyricsEndpointTest {

    @Test
    fun resolvesTheSpicyRouteOnTheConfiguredServer() {
        assertEquals(
            "https://lyrics.example.test/api/spicy-lyrics",
            SpicyLyricsEndpoint.fromServerBase("https://lyrics.example.test"),
        )
    }

    @Test
    fun preservesAConfiguredBackendBasePath() {
        assertEquals(
            "https://lyrics.example.test/musikku/api/spicy-lyrics",
            SpicyLyricsEndpoint.fromServerBase("https://lyrics.example.test/musikku/"),
        )
    }

    @Test
    fun rejectsBlankMalformedAndCredentialBearingBases() {
        assertNull(SpicyLyricsEndpoint.fromServerBase(""))
        assertNull(SpicyLyricsEndpoint.fromServerBase("not a URL"))
        assertNull(SpicyLyricsEndpoint.fromServerBase("https://user:password@lyrics.example.test"))
        assertNull(SpicyLyricsEndpoint.fromServerBase("https://lyrics.example.test?token=secret"))
    }
}
