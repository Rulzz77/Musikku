package com.music.bitchord.ui.replay

import com.music.bitchord.data.stats.ReplayPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayYearStoryTest {

    @Test
    fun monthBreakdownAppearsOnlyForYearlyReplayWithMonthlyData() {
        assertTrue(replayStoryPages(ReplayPeriod.THIS_YEAR, hasMonthlyData = true)
            .contains(ReplayStoryPage.MONTHS))
        assertFalse(replayStoryPages(ReplayPeriod.THIS_YEAR, hasMonthlyData = false)
            .contains(ReplayStoryPage.MONTHS))
        assertFalse(replayStoryPages(ReplayPeriod.THIS_MONTH, hasMonthlyData = true)
            .contains(ReplayStoryPage.MONTHS))
        assertFalse(replayStoryPages(ReplayPeriod.THIS_WEEK, hasMonthlyData = true)
            .contains(ReplayStoryPage.MONTHS))
        assertFalse(replayStoryPages(ReplayPeriod.ALL_TIME, hasMonthlyData = true)
            .contains(ReplayStoryPage.MONTHS))
    }

    @Test
    fun monthBreakdownSitsBeforeTheClosingSummary() {
        val pages = replayStoryPages(ReplayPeriod.THIS_YEAR, hasMonthlyData = true)
        assertTrue(pages.indexOf(ReplayStoryPage.MONTHS) < pages.indexOf(ReplayStoryPage.SUMMARY))
        assertEquals(ReplayStoryPage.INTRO, pages.first())
        assertEquals(ReplayStoryPage.SUMMARY, pages.last())
    }
}
