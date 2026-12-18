package com.music.bitchord.playback.audio

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.player.LyricsAutoSyncState
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsAutoSyncEngineTest {

    @Test
    fun rejectsLyricsWithoutEnoughTimedLines() {
        val engine = LyricsAutoSyncEngine { _, _ -> }
        engine.start(
            songId = "track-a",
            lines = listOf(LyricLine(1_000L, "one"), LyricLine(2_000L, "two")),
            isPlaying = { true },
            currentPositionMs = { 1_500L },
            previousOffsetMs = 0,
        )

        assertEquals(LyricsAutoSyncState.Failed("track-a", needsPlayback = false), engine.state.value)
        engine.cancel()
    }

    @Test
    fun asksForPlaybackBeforeListening() {
        val engine = LyricsAutoSyncEngine { _, _ -> }
        engine.start(
            songId = "track-b",
            lines = listOf(
                LyricLine(1_000L, "one"),
                LyricLine(2_000L, "two"),
                LyricLine(3_000L, "three"),
            ),
            isPlaying = { false },
            currentPositionMs = { 1_500L },
            previousOffsetMs = 250,
        )

        assertEquals(LyricsAutoSyncState.Failed("track-b", needsPlayback = true), engine.state.value)
        engine.cancel()
    }
    @Test
    fun recoversKnownOffsetFromTimedLyricEnvelope() {
        val engine = LyricsAutoSyncEngine { _, _ -> }
        val lines = listOf(
            LyricLine(1_000L, "one", sungUntilMs = 1_600L),
            LyricLine(3_200L, "two", sungUntilMs = 3_800L),
            LyricLine(5_400L, "three", sungUntilMs = 6_000L),
            LyricLine(7_600L, "four", sungUntilMs = 8_200L),
        )
        val positions = LongArray(300) { it * 40L }
        val heard = FloatArray(positions.size) { index ->
            val lyricClock = positions[index] + 500L
            if (lines.any { line ->
                    lyricClock in line.timeMs..(line.sungUntilMs ?: line.timeMs)
                }
            ) 1f else 0.05f
        }

        assertEquals(500, engine.computeBestOffset(lines, positions, heard) ?: -1)
        engine.cancel()
    }

    @Test
    fun recoversNegativeOffsetWhenLyricsLeadTheAudio() {
        val engine = LyricsAutoSyncEngine { _, _ -> }
        val lines = listOf(
            LyricLine(1_000L, "one", sungUntilMs = 1_600L),
            LyricLine(3_200L, "two", sungUntilMs = 3_800L),
            LyricLine(5_400L, "three", sungUntilMs = 6_000L),
            LyricLine(7_600L, "four", sungUntilMs = 8_200L),
        )
        val positions = LongArray(300) { it * 40L }
        val heard = FloatArray(positions.size) { index ->
            val lyricClock = positions[index] - 750L
            if (lines.any { line ->
                    lyricClock in line.timeMs..(line.sungUntilMs ?: line.timeMs)
                }
            ) 1f else 0.05f
        }

        assertEquals(-750, engine.computeBestOffset(lines, positions, heard) ?: Int.MAX_VALUE)
        engine.cancel()
    }

    @Test
    fun rejectsFlatAudioEnvelopeInsteadOfGuessingOffset() {
        val engine = LyricsAutoSyncEngine { _, _ -> }
        val lines = listOf(
            LyricLine(1_000L, "one", sungUntilMs = 1_600L),
            LyricLine(3_200L, "two", sungUntilMs = 3_800L),
            LyricLine(5_400L, "three", sungUntilMs = 6_000L),
        )
        val positions = LongArray(300) { it * 40L }
        val heard = FloatArray(positions.size) { 0.2f }

        assertEquals(null, engine.computeBestOffset(lines, positions, heard))
        engine.cancel()
    }

}
