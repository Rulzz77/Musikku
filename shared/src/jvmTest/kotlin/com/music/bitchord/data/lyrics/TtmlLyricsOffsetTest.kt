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
                  <span begin="1.000" end="1.250">Hel</span><span begin="1.250" end="1.500">lo </span>
                  <span begin="1.500" end="2.000">world</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()
    }

    @Test
    fun appliesAppleLyricOffsetToLineWordsAndSyllables() {
        val line = TtmlLyrics.parse(document("0.500")).single()
        val firstWord = line.words.first()

        assertEquals(1_500L, line.timeMs)
        assertEquals("Hello", firstWord.text)
        assertEquals(1_500L, firstWord.startMs)
        assertEquals(2_000L, firstWord.endMs)
        assertEquals(2, firstWord.syllables.size)
        assertEquals(1_500L, firstWord.syllables[0].startMs)
        assertEquals(1_750L, firstWord.syllables[0].endMs)
        assertEquals(1_750L, firstWord.syllables[1].startMs)
        assertEquals(2_000L, firstWord.syllables[1].endMs)
        assertEquals(2_000L, line.words.last().startMs)
        assertEquals(2_500L, line.words.last().endMs)
    }

    @Test
    fun leavesTimestampsUntouchedWhenOffsetIsAbsent() {
        val line = TtmlLyrics.parse(document()).single()
        val firstWord = line.words.first()

        assertEquals(1_000L, line.timeMs)
        assertEquals(1_000L, firstWord.startMs)
        assertEquals(1_250L, firstWord.syllables.first().endMs)
        assertEquals(1_250L, firstWord.syllables.last().startMs)
        assertEquals(2_000L, line.words.last().endMs)
    }

    @Test
    fun negativeOffsetNeverProducesNegativePlaybackTimes() {
        val line = TtmlLyrics.parse(document("-1.500")).single()

        assertEquals(0L, line.timeMs)
        assertEquals(2, line.words.first().syllables.size)
        assertTrue(line.words.all { it.startMs >= 0L && it.endMs >= 0L })
        assertTrue(line.words.flatMap { it.syllables }.all { it.startMs >= 0L && it.endMs >= 0L })
    }
}
