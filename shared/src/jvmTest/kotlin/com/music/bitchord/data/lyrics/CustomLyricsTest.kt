package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomLyricsTest {
    @Test
    fun `parses enhanced LRC as word synced lyrics`() {
        val parsed = assertNotNull(
            CustomLyrics.parse("[00:01.00]<00:01.00>Hello <00:01.50>world"),
        )
        assertEquals(CustomLyrics.Format.WORD_SYNCED, parsed.format)
        assertEquals("Hello world", parsed.lines.first { !it.isGap }.text)
        assertTrue(parsed.lines.first { !it.isGap }.isWordSynced)
    }

    @Test
    fun `parses ordinary LRC as line synced lyrics`() {
        val parsed = assertNotNull(
            CustomLyrics.parse("[00:01.20]First line\n[00:03.40]Second line"),
        )
        assertEquals(CustomLyrics.Format.LINE_SYNCED, parsed.format)
        assertEquals("First line", parsed.lines.first { !it.isGap }.text)
        assertEquals(1_200L, parsed.lines.first { !it.isGap }.timeMs)
    }

    @Test
    fun `parses plain text without inventing timestamps`() {
        val parsed = assertNotNull(CustomLyrics.parse("First line\n\nSecond line"))
        assertEquals(CustomLyrics.Format.PLAIN, parsed.format)
        assertEquals(listOf("First line", "Second line"), parsed.lines.map { it.text })
        assertTrue(parsed.lines.all { it.timeMs == 0L })
    }

    @Test
    fun `rejects empty or over limit text`() {
        assertNull(CustomLyrics.parse("   "))
        assertNull(CustomLyrics.parse("x".repeat(CustomLyrics.MAX_BYTES + 1)))
    }

    @Test
    fun `parses enhanced LRC with whole-second line and word timestamps`() {
        val parsed = assertNotNull(
            CustomLyrics.parse("[00:01]<00:01>Alpha <00:02>beta<00:03>"),
        )

        assertEquals(CustomLyrics.Format.WORD_SYNCED, parsed.format)
        val line = parsed.lines.first { !it.isGap }
        assertEquals(1_000L, line.timeMs)
        assertEquals("Alpha beta", line.text)
        assertTrue(line.isWordSynced)
    }

    @Test
    fun `parses enhanced LRC single-digit fractions as tenths of a second`() {
        val parsed = assertNotNull(
            CustomLyrics.parse("[00:01.5]<00:01.5>Alpha <00:02.1>beta<00:02.9>"),
        )

        assertEquals(CustomLyrics.Format.WORD_SYNCED, parsed.format)
        val line = parsed.lines.first { !it.isGap }
        assertEquals(1_500L, line.timeMs)
        assertEquals("Alpha beta", line.text)
        assertTrue(line.isWordSynced)
    }

}
