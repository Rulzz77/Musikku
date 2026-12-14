package com.music.bitchord.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserUserAgentTest {
    @Test
    fun `removes WebView markers and keeps the device Chrome version`() {
        val input = "Mozilla/5.0 (Linux; Android 14; Pixel 8; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/129.0.0.0 Mobile Safari/537.36"
        val result = browserUserAgent(input)

        assertFalse(result.contains("; wv"))
        assertFalse(result.contains("Version/4.0"))
        assertTrue(result.contains("Android 14"))
        assertTrue(result.contains("Chrome/129.0.0.0"))
    }

    @Test
    fun `uses a mobile fallback when platform user agent is missing or unsupported`() {
        assertTrue(browserUserAgent(null).contains("Android 14"))
        assertTrue(browserUserAgent("unknown").contains("Chrome/129.0.0.0"))
    }
}
