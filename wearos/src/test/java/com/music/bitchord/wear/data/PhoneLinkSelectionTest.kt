package com.music.bitchord.wear.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLinkSelectionTest {

    @Test
    fun `same phone selection keeps its speaker session`() {
        assertFalse(shouldStopSpeakerForPhoneSwitch("phone-a", "phone-a"))
    }

    @Test
    fun `switching phones stops the previous speaker session`() {
        assertTrue(shouldStopSpeakerForPhoneSwitch("phone-a", "phone-b"))
    }

    @Test
    fun `losing the selected phone stops its speaker session`() {
        assertTrue(shouldStopSpeakerForPhoneSwitch("phone-a", null))
    }

    @Test
    fun `new selection clears any stale speaker session`() {
        assertTrue(shouldStopSpeakerForPhoneSwitch(null, "phone-b"))
    }
}
