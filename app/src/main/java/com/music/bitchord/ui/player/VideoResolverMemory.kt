package com.music.bitchord.ui.player

import com.music.bitchord.data.BoundedLruCache

/**
 * Session-scoped, bounded memory of video resolver decisions.
 *
 * These decisions are cheap to rebuild from the resolver. Keeping them for
 * the life of a process avoids repeating known misses/refusals, while a
 * bounded LRU prevents a long listening session from retaining every video
 * the user has ever played.
 */
internal class VideoResolverMemory(
    maxRememberedVideos: Int = DEFAULT_MAX_REMEMBERED_VIDEOS,
    private val maxRefusedClientsPerVideo: Int = DEFAULT_MAX_REFUSED_CLIENTS,
) {
    init {
        require(maxRefusedClientsPerVideo > 0) {
            "maxRefusedClientsPerVideo must be greater than zero"
        }
    }

    private val noPicture = BoundedLruCache<String, Boolean>(maxRememberedVideos)
    private val ageGated = BoundedLruCache<String, Boolean>(maxRememberedVideos)
    private val refused = BoundedLruCache<String, LinkedHashSet<String>>(maxRememberedVideos)

    @Synchronized
    fun hasNoPicture(videoId: String): Boolean = noPicture[videoId] == true

    @Synchronized
    fun rememberNoPicture(videoId: String) {
        if (videoId.isNotBlank()) noPicture[videoId] = true
    }

    @Synchronized
    fun forgetNoPicture(videoId: String) {
        noPicture.remove(videoId)
    }

    @Synchronized
    fun isAgeGated(videoId: String): Boolean = ageGated[videoId] == true

    @Synchronized
    fun rememberAgeGated(videoId: String) {
        if (videoId.isNotBlank()) ageGated[videoId] = true
    }

    /** Returns a snapshot so callers cannot mutate the bounded internal entry. */
    @Synchronized
    fun refusedProfiles(videoId: String): Set<String> =
        refused[videoId]?.toSet().orEmpty()

    /**
     * Remembers one refused client. A fourth refusal is not stored: the
     * resolver has a fixed retry ceiling and must not grow a per-video set.
     */
    @Synchronized
    fun rememberRefusedClient(videoId: String, profileId: String): Boolean {
        if (videoId.isBlank() || profileId.isBlank()) return false
        val profiles = refused[videoId] ?: LinkedHashSet()
        if (profileId in profiles || profiles.size >= maxRefusedClientsPerVideo) return false
        profiles += profileId
        refused[videoId] = profiles
        return true
    }

    /** Sign-in/sign-out changes can change age-gate and stream availability. */
    @Synchronized
    fun clearForSessionChange() {
        noPicture.clear()
        ageGated.clear()
        refused.clear()
    }

    private companion object {
        const val DEFAULT_MAX_REMEMBERED_VIDEOS = 128
        const val DEFAULT_MAX_REFUSED_CLIENTS = 3
    }
}
