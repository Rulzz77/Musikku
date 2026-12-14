package com.music.bitchord.auth

/**
 * Returns the device's mobile Chrome user agent without Android WebView's
 * legacy markers. Some identity providers reject the `; wv` and
 * `Version/4.0` pair as an obsolete Android Browser; preserve the actual
 * device and Chrome version instead of pretending to be a desktop browser.
 *
 * A known mobile Chrome string is the fallback when the platform string is
 * absent or is not recognizably Chrome.
 */
internal fun browserUserAgent(platformUserAgent: String?): String {
    val stripped = platformUserAgent
        ?.replace("; wv", "")
        ?.replace(WEBVIEW_VERSION_TOKEN, "")
        ?.replace("  ", " ")
        ?.trim()
    return stripped?.takeIf { it.contains("Chrome/") } ?: FALLBACK_USER_AGENT
}

private val WEBVIEW_VERSION_TOKEN = Regex("""Version/\d+(\.\d+)*\s*""")

private const val FALLBACK_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; SM-S921U; Build/UP1A.231005.007) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"
