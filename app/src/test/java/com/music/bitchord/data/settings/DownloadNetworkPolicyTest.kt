package com.music.bitchord.data.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadNetworkPolicyTest {

    @Test
    fun `Wi-Fi-only allows downloads over Wi-Fi`() {
        assertTrue(downloadsAllowedOnConnection(wifiOnlyDownloads = true, connectedToWifi = true))
    }

    @Test
    fun `Wi-Fi-only blocks a connected non-Wi-Fi network`() {
        // Cellular and Ethernet are both non-Wi-Fi transports for this policy.
        assertFalse(downloadsAllowedOnConnection(wifiOnlyDownloads = true, connectedToWifi = false))
    }

    @Test
    fun `Wi-Fi-only leaves offline errors to the downloader`() {
        assertTrue(downloadsAllowedOnConnection(wifiOnlyDownloads = true, connectedToWifi = null))
    }

    @Test
    fun `turning Wi-Fi-only off permits any network`() {
        assertTrue(downloadsAllowedOnConnection(wifiOnlyDownloads = false, connectedToWifi = true))
        assertTrue(downloadsAllowedOnConnection(wifiOnlyDownloads = false, connectedToWifi = false))
        assertTrue(downloadsAllowedOnConnection(wifiOnlyDownloads = false, connectedToWifi = null))
    }
}
