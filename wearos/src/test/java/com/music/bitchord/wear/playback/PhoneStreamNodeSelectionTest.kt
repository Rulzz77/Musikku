package com.music.bitchord.wear.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneStreamNodeSelectionTest {

    @Test
    fun `stream uses only the phone selected by PhoneLink`() {
        assertEquals("phone-b", PhoneStreamDataSource.selectedPhoneStreamNode("phone-b"))
    }

    @Test
    fun `stream never substitutes another reachable phone when selection is stale`() {
        // ChannelClient will surface the disconnected node. Falling back to a
        // different phone would pair its command path with the wrong audio.
        assertEquals("phone-old", PhoneStreamDataSource.selectedPhoneStreamNode("phone-old"))
    }

    @Test
    fun `stream requires a nonblank persisted selection`() {
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode(null))
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode(""))
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode(" "))
    }
}
