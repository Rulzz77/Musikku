package com.music.bitchord.auth

private val WEBVIEW_VERSION_TOKEN = Regex("""Version/\\d+(\\.\\d+)*\\s*""")

private const val FALLBACK_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; SM-S921U; Build/UP1A.231005.007) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"

/**
 * Removes Android WebView markers while keeping the device and Chrome version.
 * A mobile Chrome fallback is used only when the platform user agent is
 * unavailable or does not identify a Chrome-based browser.
 */
internal fun browserUserAgent(platformUserAgent: String?): String {
    val stripped = platformUserAgent
        ?.replace("; wv", "")
        ?.replace(WEBVIEW_VERSION_TOKEN, "")
        ?.replace("  ", " ")
        ?.trim()
    return stripped?.takeIf { it.contains("Chrome/") } ?: FALLBACK_USER_AGENT
}
