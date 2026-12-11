package com.music.bitchord.data.lyrics

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Resolves the Spicy Lyrics route on the backend the app is currently using.
 *
 * The server owns the Spicy Lyrics API key. Android only sends track metadata
 * to this same-origin route and never receives or stores that key.
 */
internal object SpicyLyricsEndpoint {
    fun fromServerBase(serverBase: String): String? {
        val base = serverBase.trim().toHttpUrlOrNull() ?: return null
        if (base.username.isNotEmpty() || base.password.isNotEmpty()) return null
        if (base.query != null || base.fragment != null) return null

        return base.newBuilder()
            .addPathSegment("api")
            .addPathSegment("spicy-lyrics")
            .build()
            .toString()
    }
}
