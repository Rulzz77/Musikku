package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TtmlLyricsOffsetTest {
    private fun document(offset: String? = null): String {
        val metadata = offset?.let { """<head><metadata><audio lyricOffset="$it"/></metadata></head>""" }.orEmpty()
        return """
            <tt>
              $metadata
              <body><div>
                <p begin="1.000" end="2.000">
                  <span begin="1.000" end="1.500">Hello </span>
                  <span begin="1.500" end="2.000">world</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()
    }

    @Test
    fun appliesAppleLyricOffsetToLineWordsAndSyllables() {
        val line = TtmlLyrics.parse(document("500")).single()

        assertEquals(1_500L, line.timeMs)
        assertEquals(1_500L, line.words.first().startMs)
        assertEquals(2_000L, line.words.first().endMs)
        assertEquals(1_500L, line.words.first().syllables.first().startMs)
        assertEquals(2_000L, line.words.last().startMs)
        assertEquals(2_500L, line.words.last().endMs)
    }

    @Test
    fun leavesTimestampsUntouchedWhenOffsetIsAbsent() {
        val line = TtmlLyrics.parse(document()).single()

        assertEquals(1_000L, line.timeMs)
        assertEquals(1_000L, line.words.first().startMs)
        assertEquals(2_000L, line.words.last().endMs)
    }

    @Test
    fun negativeOffsetNeverProducesNegativePlaybackTimes() {
        val line = TtmlLyrics.parse(document("-1500")).single()

        assertEquals(0L, line.timeMs)
        assertTrue(line.words.all { it.startMs >= 0L && it.endMs >= 0L })
        assertTrue(line.words.flatMap { it.syllables }.all { it.startMs >= 0L && it.endMs >= 0L })
    }
}
