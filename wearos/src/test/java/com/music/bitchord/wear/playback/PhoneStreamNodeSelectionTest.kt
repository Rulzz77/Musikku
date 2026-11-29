package com.music.bitchord.wear.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneStreamNodeSelectionTest {

    @Test
    fun `stream uses only the phone selected by PhoneLink`() {
        assertEquals(
            "phone-b",
            PhoneStreamDataSource.selectedPhoneStreamNode(
                selectedNode = "phone-b",
                reachableNodes = listOf("phone-a", "phone-b"),
            ),
        )
    }

    @Test
    fun `stream does not silently switch to another reachable phone`() {
        assertNull(
            PhoneStreamDataSource.selectedPhoneStreamNode(
                selectedNode = "phone-old",
                reachableNodes = listOf("phone-a"),
            ),
        )
    }

    @Test
    fun `stream requires a persisted selection`() {
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode(null, listOf("phone-a")))
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode("", listOf("phone-a")))
        assertNull(PhoneStreamDataSource.selectedPhoneStreamNode(" ", listOf("phone-a")))
    }
}
