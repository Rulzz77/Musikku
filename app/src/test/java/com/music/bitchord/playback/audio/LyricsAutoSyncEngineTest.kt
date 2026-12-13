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
}
