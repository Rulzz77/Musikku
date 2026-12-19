package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsProviderExpansionTest {
    @Test
    fun lrcCxRejectsSameArtistAndRuntimeWhenTheTitleIsDifferent() {
        val candidates = listOf(
            LrcCx.Hit(
                title = "Laut Kidul",
                artist = "Denny Caknan",
                duration = 281.0,
                lrc = "[00:01.00]Wrong song",
            ),
            LrcCx.Hit(
                title = "Tanpo Tresnamu",
                artist = "Denny Caknan",
                duration = 281_000.0,
                lrc = "[00:01.00]Correct song",
                score = 1.0,
            ),
        )

        val selected = LrcCx.rankedHits(
            candidates,
            title = "Tanpo Tresnamu",
            artist = "Denny Caknan",
            durationMs = 281_000L,
        )

        assertEquals("Tanpo Tresnamu", selected.firstOrNull()?.title)
    }

    @Test
    fun lrcCxRejectsARecordingWithAnIncompatibleRuntime() {
        val hit = LrcCx.Hit(
            title = "Tanpo Tresnamu",
            artist = "Denny Caknan",
            duration = 305.0,
            lrc = "[00:01.00]Wrong edit",
        )

        assertTrue(!LrcCx.isCompatible(hit, "Tanpo Tresnamu", "Denny Caknan", 281_000L))
    }

    @Test
    fun neteaseChoosesTheExactSongRatherThanAnotherTrackByTheSameArtist() {
        val candidates = listOf(
            NetEase.SongCandidate(1L, "Laut Kidul", emptyList(), listOf("Denny Caknan"), 281_000L),
            NetEase.SongCandidate(2L, "Tanpo Tresnamu", emptyList(), listOf("Denny Caknan"), 281_000L),
        )

        val selected = NetEase.bestSong(candidates, "Tanpo Tresnamu", "Denny Caknan", 281_000L)

        assertEquals(2L, selected?.id)
    }

    @Test
    fun neteaseRejectsTheRightTitleWhenTheRuntimeIsForAnotherEdit() {
        val candidates = listOf(
            NetEase.SongCandidate(2L, "Tanpo Tresnamu", emptyList(), listOf("Denny Caknan"), 305_000L),
        )

        assertNull(NetEase.bestSong(candidates, "Tanpo Tresnamu", "Denny Caknan", 281_000L))
    }

    @Test
    fun neteasePrefersWordTimedYrcAndKeepsItsWordBoundaries() {
        val raw = """
            {
              "yrc": {
                "lyric": "[1000,2500](1000,500,-1)Hello (1500,1000,-1)world"
              },
              "lrc": {
                "lyric": "[00:01.00]Line-only fallback"
              }
            }
        """.trimIndent()

        val lines = NetEase.parseLyricsResponse(raw)

        assertNotNull(lines)
        assertEquals(1, lines.size)
        assertTrue(lines.single().isWordSynced)
        assertEquals(listOf("Hello", "world"), lines.single().words.map(LyricWord::text))
        assertEquals(1_000L, lines.single().timeMs)
    }

    @Test
    fun neteaseFallsBackToLrcWhenYrcIsUnavailable() {
        val raw = """{"lrc":{"lyric":"[00:01.00]First line\n[00:02.00]Second line"}}"""

        val lines = NetEase.parseLyricsResponse(raw)

        assertNotNull(lines)
        assertEquals(listOf("First line", "Second line"), lines.map(LyricLine::text))
        assertTrue(lines.none { it.isWordSynced })
    }
}
