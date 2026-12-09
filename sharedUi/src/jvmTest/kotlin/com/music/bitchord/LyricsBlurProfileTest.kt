package com.music.bitchord

import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.player.lyricLineBlurForDistance
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsBlurProfileTest {

    @Test
    fun activeLineRemainsSharpInBothLayouts() {
        assertEquals(0.dp, lyricLineBlurForDistance(0, centerFocus = true))
        assertEquals(0.dp, lyricLineBlurForDistance(0, centerFocus = false))
    }

    @Test
    fun centeredLayoutBuildsAVisibleBlurRampAndCapsAtItsLastRow() {
        assertEquals(1.25.dp, lyricLineBlurForDistance(1, centerFocus = true))
        assertEquals(2.5.dp, lyricLineBlurForDistance(2, centerFocus = true))
        assertEquals(3.75.dp, lyricLineBlurForDistance(3, centerFocus = true))
        assertEquals(5.dp, lyricLineBlurForDistance(4, centerFocus = true))
        assertEquals(5.dp, lyricLineBlurForDistance(50, centerFocus = true))
    }

    @Test
    fun phoneLayoutUsesTheExtraDistanceAvailableBelowTheSungLine() {
        assertEquals(1.25.dp, lyricLineBlurForDistance(1, centerFocus = false))
        assertEquals(5.dp, lyricLineBlurForDistance(4, centerFocus = false))
        assertEquals(6.25.dp, lyricLineBlurForDistance(5, centerFocus = false))
        assertEquals(6.25.dp, lyricLineBlurForDistance(50, centerFocus = false))
    }

    @Test
    fun negativeDistanceCannotBlurTheActiveLine() {
        assertEquals(0.dp, lyricLineBlurForDistance(-1, centerFocus = true))
        assertEquals(0.dp, lyricLineBlurForDistance(-10, centerFocus = false))
    }
}
