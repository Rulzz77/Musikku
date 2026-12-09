package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpicyLyricsTest {

    @Test
    fun buildsMetadataSearchUrlWithoutExposingCredentials() {
        val url = SpicyLyrics.requestUrl(
            endpoint = "https://lyrics.example.test/api/spicy-lyrics",
            title = "Track title",
            artist = "Artist name",
            album = "Album name",
            durationMs = 213_573L,
        )
        assertNotNull(url)
        assertTrue(url.contains("title=Track%20title"))
        assertTrue(url.contains("artist=Artist%20name"))
        assertTrue(url.contains("album=Album%20name"))
        assertTrue(url.contains("duration=213.573"))
        assertTrue(!url.contains("Bearer"))
    }

    @Test
    fun parsesSyllableTimingAndRequiredCommunityAttribution() {
        val parsed = SpicyLyrics.parse(
            """
            {
              "Status": 200,
              "Body": {
                "source": "spicy_lyrics",
                "Type": "Syllable",
                "UploadAttribution": {
                  "Uploader": {"username":"uploader","url":"https://example.test/uploader"},
                  "Maker": {"username":"maker","url":"https://example.test/maker"}
                },
                "SongWriters": ["Writer One"],
                "Content": [{
                  "Type": "Vocal",
                  "OppositeAligned": false,
                  "Lead": {
                    "StartTime": 1.0,
                    "EndTime": 2.2,
                    "Syllables": [
                      {"Text":"Hel","StartTime":1.0,"EndTime":1.2,"IsPartOfWord":true},
                      {"Text":"lo","StartTime":1.2,"EndTime":1.5,"IsPartOfWord":false},
                      {"Text":"world","StartTime":1.6,"EndTime":2.2,"IsPartOfWord":false}
                    ]
                  }
                }]
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals("Spicy Lyrics", parsed.attribution.providerName)
        assertEquals("Spicy Lyrics Community", parsed.attribution.originName)
        assertEquals("uploader", parsed.attribution.uploader?.name)
        assertEquals("https://example.test/maker", parsed.attribution.maker?.url)
        assertEquals(listOf("Writer One"), parsed.attribution.songwriters)
        val line = parsed.lines.single()
        assertEquals("Hello world", line.text)
        assertEquals(1_000L, line.timeMs)
        assertEquals(2_200L, line.sungUntilMs)
        assertTrue(line.isWordSynced)
        assertEquals(listOf("Hello", "world"), line.words.map(LyricWord::text))
        assertEquals(LyricAlignment.Start, line.alignment)
    }

    @Test
    fun parsesLineTimedContentWithoutALeadWrapper() {
        val parsed = SpicyLyrics.parse(
            """
            {
              "Status": 200,
              "Body": {
                "source": "apple_music",
                "Type": "Line",
                "Content": [{
                  "Type":"Vocal",
                  "Text":"Line one",
                  "StartTime":3.25,
                  "EndTime":4.5,
                  "OppositeAligned":true
                }]
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals("Spicy Lyrics", parsed.attribution.providerName)
        assertEquals("Apple Music", parsed.attribution.originName)
        assertEquals(3_250L, parsed.lines.single().timeMs)
        assertTrue(!parsed.lines.single().isWordSynced)
        assertEquals(4_500L, parsed.lines.single().sungUntilMs)
        assertEquals(LyricAlignment.End, parsed.lines.single().alignment)
    }

    @Test
    fun infersDuetAlignmentFromAgentWhenOppositeFlagIsAbsent() {
        val parsed = SpicyLyrics.parse(
            """
            {
              "Status":200,
              "Body": {
                "Type":"Line",
                "Content":[
                  {"Type":"Vocal","Agent":"v1","Text":"Lead line","StartTime":1.0,"EndTime":2.0},
                  {"Type":"Vocal","Agent":"v2","Text":"Answer line","StartTime":2.0,"EndTime":3.0}
                ]
              }
            }
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals(
            listOf(LyricAlignment.Start, LyricAlignment.End),
            parsed.lines.map(LyricLine::alignment),
        )
    }

    @Test
    fun parsesStaticLineArrayAndUnknownOrigin() {
        val parsed = SpicyLyrics.parse(
            """
            {
              "Status":200,
              "Body": {
                "Type":"Static",
                "Lines":[{"Text":"Plain line one"},{"Text":"Plain line two"}]
              }
            }
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals("Unknown source", parsed.attribution.originName)
        assertEquals(listOf("Plain line one", "Plain line two"), parsed.lines.map(LyricLine::text))
        assertTrue(parsed.lines.all { it.timeMs == 0L && !it.isWordSynced })
    }

    @Test
    fun refusesNonSuccessAndEmptyLyricsResponses() {
        assertNull(SpicyLyrics.parse("""{"Status":404,"Body":{}}"""))
        assertNull(SpicyLyrics.parse("""{"Status":200,"Body":{"Type":"Static","Lines":[]}}"""))
    }
}
