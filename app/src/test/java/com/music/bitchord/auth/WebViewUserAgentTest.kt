package com.music.bitchord.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewUserAgentTest {

    @Test
    fun stripsWebViewMarkersAndKeepsTheRealChromeVersion() {
        val input = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A.240205.004; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/121.0.6167.143 " +
            "Mobile Safari/537.36"

        val result = browserUserAgent(input)

        assertFalse(result.contains("; wv"))
        assertFalse(result.contains("Version/4.0"))
        assertTrue(result.contains("Chrome/121.0.6167.143"))
        assertTrue(result.contains("Android 14"))
    }

    @Test
    fun fallsBackWhenPlatformAgentIsMissingOrNotChrome() {
        val missing = browserUserAgent(null)
        val unsupported = browserUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")

        assertEquals(missing, unsupported)
        assertTrue(missing.contains("Android 14"))
        assertTrue(missing.contains("Chrome/"))
    }
}
