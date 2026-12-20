package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixDetailThrottleTest {
    @Test
    fun `first status is published immediately`() {
        assertTrue(automixDetailRefreshDue(null, 100L))
    }

    @Test
    fun `identical human-readable status is not rebuilt inside the interval`() {
        assertFalse(automixDetailRefreshDue(1_000L, 1_249L))
    }

    @Test
    fun `status refreshes at the interval boundary`() {
        assertTrue(automixDetailRefreshDue(1_000L, 1_250L))
    }

    @Test
    fun `disabling the status can reset the throttle`() {
        assertTrue(automixDetailRefreshDue(null, 1_010L))
    }
}
