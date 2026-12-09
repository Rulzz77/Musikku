package com.music.bitchord

import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.player.lyricLineHaloRadiusForDistance
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsHaloProfileTest {

    @Test
    fun activeLineRemainsSharpInBothLayouts() {
        assertEquals(0.dp, lyricLineHaloRadiusForDistance(0, centerFocus = true))
        assertEquals(0.dp, lyricLineHaloRadiusForDistance(0, centerFocus = false))
    }

    @Test
    fun centeredLayoutBuildsAVisibleHaloRampAndCapsAtItsLastRow() {
        assertEquals(1.25.dp, lyricLineHaloRadiusForDistance(1, centerFocus = true))
        assertEquals(2.5.dp, lyricLineHaloRadiusForDistance(2, centerFocus = true))
        assertEquals(3.75.dp, lyricLineHaloRadiusForDistance(3, centerFocus = true))
        assertEquals(5.dp, lyricLineHaloRadiusForDistance(4, centerFocus = true))
        assertEquals(5.dp, lyricLineHaloRadiusForDistance(50, centerFocus = true))
    }

    @Test
    fun phoneLayoutUsesTheExtraDistanceAvailableBelowTheSungLine() {
        assertEquals(1.25.dp, lyricLineHaloRadiusForDistance(1, centerFocus = false))
        assertEquals(5.dp, lyricLineHaloRadiusForDistance(4, centerFocus = false))
        assertEquals(6.25.dp, lyricLineHaloRadiusForDistance(5, centerFocus = false))
        assertEquals(6.25.dp, lyricLineHaloRadiusForDistance(50, centerFocus = false))
    }

    @Test
    fun negativeDistanceCannotHaloTheActiveLine() {
        assertEquals(0.dp, lyricLineHaloRadiusForDistance(-1, centerFocus = true))
        assertEquals(0.dp, lyricLineHaloRadiusForDistance(-10, centerFocus = false))
    }
}
