package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistMembershipTest {
    @Test
    fun `parses all some and none states and strips browse prefix`() {
        val response = Json.parseToJsonElement(
            """
            {
              "contents": [{
                "addToPlaylistRenderer": {
                  "playlists": [
                    {"playlistAddToOptionRenderer":{"playlistId":"VLPL_ALL","containsSelectedVideos":"ALL"}},
                    {"playlistAddToOptionRenderer":{"playlistId":"PL_SOME","containsSelectedVideos":"SOME"}},
                    {"playlistAddToOptionRenderer":{"playlistId":"PL_NONE","containsSelectedVideos":"NONE"}}
                  ]
                }
              }]
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseAddToPlaylistMembership(response)
        assertTrue(parsed.hasContainsState)
        assertEquals(InnertubeParser.PlaylistContainsState.ALL, parsed.states["PL_ALL"])
        assertEquals(InnertubeParser.PlaylistContainsState.SOME, parsed.states["PL_SOME"])
        assertEquals(InnertubeParser.PlaylistContainsState.NONE, parsed.states["PL_NONE"])
    }

    @Test
    fun `unknown response shape lets repository use fallback client`() {
        val parsed = InnertubeParser.parseAddToPlaylistMembership(
            Json.parseToJsonElement("""{"contents":[]}""").jsonObject,
        )
        assertFalse(parsed.hasContainsState)
        assertTrue(parsed.states.isEmpty())
    }
}
