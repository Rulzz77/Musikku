package com.music.bitchord

import com.music.bitchord.ui.player.lyricLineHaloRadiusForDistance
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsHaloProfileTest {

    @Test
    fun activeLineRemainsSharpInBothLayouts() {
        assertEquals(0f, lyricLineHaloRadiusForDistance(0, centerFocus = true), 0.001f)
        assertEquals(0f, lyricLineHaloRadiusForDistance(0, centerFocus = false), 0.001f)
    }

    @Test
    fun centeredLayoutBuildsAVisibleHaloRampAndCapsAtItsLastRow() {
        assertEquals(1.25f, lyricLineHaloRadiusForDistance(1, centerFocus = true), 0.001f)
        assertEquals(2.5f, lyricLineHaloRadiusForDistance(2, centerFocus = true), 0.001f)
        assertEquals(3.75f, lyricLineHaloRadiusForDistance(3, centerFocus = true), 0.001f)
        assertEquals(5f, lyricLineHaloRadiusForDistance(4, centerFocus = true), 0.001f)
        assertEquals(5f, lyricLineHaloRadiusForDistance(50, centerFocus = true), 0.001f)
    }

    @Test
    fun phoneLayoutUsesTheExtraDistanceAvailableBelowTheSungLine() {
        assertEquals(1.25f, lyricLineHaloRadiusForDistance(1, centerFocus = false), 0.001f)
        assertEquals(5f, lyricLineHaloRadiusForDistance(4, centerFocus = false), 0.001f)
        assertEquals(6.25f, lyricLineHaloRadiusForDistance(5, centerFocus = false), 0.001f)
        assertEquals(6.25f, lyricLineHaloRadiusForDistance(50, centerFocus = false), 0.001f)
    }

    @Test
    fun negativeDistanceCannotHaloTheActiveLine() {
        assertEquals(0f, lyricLineHaloRadiusForDistance(-1, centerFocus = true), 0.001f)
        assertEquals(0f, lyricLineHaloRadiusForDistance(-10, centerFocus = false), 0.001f)
    }
}
