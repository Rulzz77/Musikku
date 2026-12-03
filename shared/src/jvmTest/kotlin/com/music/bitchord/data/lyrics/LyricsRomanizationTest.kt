package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals

class LyricsRomanizationTest {
    @Test
    fun hyphenatedWordsStayTogether() {
        assertEquals(
            "Doki-doki!",
            LyricsTranslation.normalizeRomanizedText("ドキドキ!", "doki - doki!"),
        )
    }

    @Test
    fun apostropheSplitContractionsAreJoinedAndSourceCasingIsRetained() {
        assertEquals(
            "I'm here.",
            LyricsTranslation.normalizeRomanizedText("I'm ここ。", "i ' m here."),
        )
    }

    @Test
    fun sentenceStartsAreCapitalizedWhileOriginalLatinWordsKeepTheirSpelling() {
        assertEquals(
            "Watashi wa AI? Nante!",
            LyricsTranslation.normalizeRomanizedText("私は AI? なんて!", "watashi wa ai? nante!"),
        )
    }

    @Test
    fun trailingEllipsesDoNotCapitalizeTheFollowingWord() {
        assertEquals(
            "Mou... mada",
            LyricsTranslation.normalizeRomanizedText("もう...まだ", "mou... mada"),
        )
    }

    @Test
    fun latinScriptPreservationSupportsAccentedWords() {
        assertEquals(
            "CRÈME brûlée!",
            LyricsTranslation.normalizeRomanizedText("CRÈME brûlée!", "crème brûlée!"),
        )
    }

    @Test
    fun emptyProviderOutputIsLeftEmpty() {
        assertEquals("", LyricsTranslation.normalizeRomanizedText("こんにちは", ""))
    }
}
