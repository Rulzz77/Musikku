package com.music.bitchord

import com.music.bitchord.ui.player.lyricLineHaloRadiusForDistance
import com.music.bitchord.ui.player.lyricHaloRadiusPhysicalPx
import com.music.bitchord.ui.player.lyricHaloAlphaForSung
import com.music.bitchord.ui.player.lyricLineOpacityForOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsHaloProfileTest {

    @Test
    fun activeLineRemainsSharp() {
        assertEquals(0f, lyricLineHaloRadiusForDistance(0), 0.001f)
    }

    @Test
    fun haloGrowsByTheUpstreamCssPixelMultiplier() {
        assertEquals(1.25f, lyricLineHaloRadiusForDistance(1), 0.001f)
        assertEquals(2.5f, lyricLineHaloRadiusForDistance(2), 0.001f)
        assertEquals(3.75f, lyricLineHaloRadiusForDistance(3), 0.001f)
        assertEquals(5f, lyricLineHaloRadiusForDistance(4), 0.001f)
        assertEquals(6.25f, lyricLineHaloRadiusForDistance(5), 0.001f)
    }

    @Test
    fun haloMatchesTheExactUpstreamMaximum() {
        assertEquals(6.83125f, lyricLineHaloRadiusForDistance(6), 0.001f)
        assertEquals(6.83125f, lyricLineHaloRadiusForDistance(50), 0.001f)
    }

    @Test
    fun finishedLinesUseSpicyLyricsSungOpacity() {
        assertEquals(0.497f, lyricLineOpacityForOffset(-1), 0.001f)
        assertEquals(0.497f, lyricLineOpacityForOffset(-8), 0.001f)
    }

    @Test
    fun upcomingLinesUseSpicyLyricsNotSungOpacity() {
        assertEquals(0.51f, lyricLineOpacityForOffset(0), 0.001f)
        assertEquals(0.51f, lyricLineOpacityForOffset(1), 0.001f)
        assertEquals(0.51f, lyricLineOpacityForOffset(8), 0.001f)
    }

    @Test
    fun sungAndUpcomingLinesUseTheirOwnSpicyTextShadowOpacity() {
        assertEquals(0.85f, lyricHaloAlphaForSung(true), 0.001f)
        assertEquals(0.35f, lyricHaloAlphaForSung(false), 0.001f)
    }

    @Test
    fun cssHaloRadiusScalesToPhysicalPixelsAtPhoneDensity() {
        assertEquals(1.25f, lyricHaloRadiusPhysicalPx(1.25f, 1f), 0.001f)
        assertEquals(3.75f, lyricHaloRadiusPhysicalPx(1.25f, 3f), 0.001f)
        assertEquals(20.49375f, lyricHaloRadiusPhysicalPx(6.83125f, 3f), 0.001f)
    }

    @Test
    fun negativeDensityCannotProduceNegativeHaloRadius() {
        assertEquals(0f, lyricHaloRadiusPhysicalPx(6.83125f, -2f), 0.001f)
    }

    @Test
    fun negativeDistanceCannotHaloTheActiveLine() {
        assertEquals(0f, lyricLineHaloRadiusForDistance(-1), 0.001f)
        assertEquals(0f, lyricLineHaloRadiusForDistance(-10), 0.001f)
    }
}
