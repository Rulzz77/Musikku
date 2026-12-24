package com.music.bitchord.data.spotify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlaylistFileParserTest {
    @Test
    fun parsesSpotifyAndAppleStyleCsvHeaders() {
        val spotify = PlaylistFileParser.parse(
            "spotify.csv",
            "Track Name,Album Name,Artist Name(s),Duration (ms)\n" +
                "\"Blue, Green\",Colours,\"Artist One; Artist Two\",182000\n",
        )
        assertEquals("spotify", spotify.title)
        assertEquals(1, spotify.tracks.size)
        assertEquals("Blue, Green", spotify.tracks.single().title)
        assertEquals("Artist One; Artist Two", spotify.tracks.single().artist)
        assertEquals(182_000L, spotify.tracks.single().durationMs)

        val apple = PlaylistFileParser.parse(
            "apple.csv",
            "Name,Artist,Album,Duration\nSong,Performer,Record,3:25\n",
        )
        assertEquals("Song", apple.tracks.single().title)
        assertEquals("Performer", apple.tracks.single().artist)
        assertEquals("Record", apple.tracks.single().album)
        assertEquals(205_000L, apple.tracks.single().durationMs)
    }

    @Test
    fun parsesQuotedMultilineTsvAndDeduplicatesTracks() {
        val parsed = PlaylistFileParser.parse(
            "playlist.tsv",
            "Title\tArtist\tAlbum\nFirst song\tArtist\tAlbum\nFirst song\tArtist\tAlbum\n" +
                "\"Second\nSong\"\tOther\tCollection\n",
        )
        assertEquals(2, parsed.tracks.size)
        assertEquals("Second\nSong", parsed.tracks.last().title)
    }

    @Test
    fun parsesM3uExtendedEntriesAndTitle() {
        val parsed = PlaylistFileParser.parse(
            "mix.m3u",
            "#EXTM3U\n#PLAYLIST:Road Mix\n#EXTINF:201,Artist - First song\nfirst.mp3\n" +
                "#EXTINF:190,Second Artist — Second song\nsecond.mp3\n",
        )
        assertEquals("Road Mix", parsed.title)
        assertEquals("First song", parsed.tracks[0].title)
        assertEquals("Artist", parsed.tracks[0].artist)
        assertEquals(201_000L, parsed.tracks[0].durationMs)
        assertEquals("Second song", parsed.tracks[1].title)
    }

    @Test
    fun parsesNestedJsonTrackLists() {
        val parsed = PlaylistFileParser.parse(
            "export.json",
            """{"name":"Exported playlist","tracks":[{"track":{"name":"Song","artists":[{"name":"Artist"}],"duration_ms":210000,"album":{"name":"Record"}}}]}""",
        )
        assertEquals("Exported playlist", parsed.title)
        assertEquals("Song", parsed.tracks.single().title)
        assertEquals("Artist", parsed.tracks.single().artist)
        assertEquals(210_000L, parsed.tracks.single().durationMs)
    }

    @Test
    fun parsesPlainTextArtistTitleLines() {
        val parsed = PlaylistFileParser.parse("list.txt", "01. Artist - Song\n• Another Artist — Another Song\n")
        assertEquals(2, parsed.tracks.size)
        assertEquals("Song", parsed.tracks.first().title)
        assertEquals("Artist", parsed.tracks.first().artist)
        assertEquals("Another Song", parsed.tracks.last().title)
    }

    @Test
    fun rejectsMalformedAndOversizedFiles() {
        assertFailsWith<IllegalArgumentException> {
            PlaylistFileParser.parse("bad.csv", "Title,Artist\n\"unfinished,Artist")
        }
        assertFailsWith<IllegalArgumentException> {
            PlaylistFileParser.parse("large.txt", "x".repeat(PlaylistFileParser.MAX_TEXT_CHARS + 1))
        }
        assertTrue(runCatching { PlaylistFileParser.parse("empty.txt", "   ") }.isFailure)
    }
}
