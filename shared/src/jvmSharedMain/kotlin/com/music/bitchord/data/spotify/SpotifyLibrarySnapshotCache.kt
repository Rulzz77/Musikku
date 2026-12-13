package com.music.bitchord.data.spotify

/**
 * A cache entry for Spotify library metadata. The timestamp records when the
 * complete snapshot was read, not when an individual row was last displayed.
 */
data class SpotifyLibraryCachedValue<T>(
    val value: T,
    val checkedAtMs: Long,
)

/** Serializable-by-adapter snapshot; credentials and Spotify tokens are never stored here. */
data class SpotifyLibrarySnapshot(
    val playlists: SpotifyLibraryCachedValue<List<SpotifyPlaylist>>? = null,
    val tracksByPlaylist: Map<String, SpotifyLibraryCachedValue<List<SpotifyTrack>>> = emptyMap(),
)

/** Platform-owned persistence so the shared Spotify client remains Android-free. */
interface SpotifyLibrarySnapshotPersistence {
    fun load(accountKey: String): SpotifyLibrarySnapshot?
    fun save(accountKey: String, snapshot: SpotifyLibrarySnapshot): Boolean
}

/**
 * Durable, account-scoped snapshots for the Spotify library.
 *
 * The cache stores only playlist/track metadata. Stream URLs, auth cookies,
 * bearer tokens, and client tokens are deliberately excluded. Track snapshots
 * use a small LRU so opening many playlists cannot grow storage without bound.
 */
class SpotifyLibrarySnapshotCache(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxTrackPlaylists: Int = DEFAULT_MAX_TRACK_PLAYLISTS,
) {
    init {
        require(maxTrackPlaylists > 0) { "maxTrackPlaylists must be greater than zero" }
    }

    private val lock = Any()
    private var persistence: SpotifyLibrarySnapshotPersistence? = null
    private var activeAccountKey: String? = null
    private var activeSnapshot = SpotifyLibrarySnapshot()

    fun installPersistence(storage: SpotifyLibrarySnapshotPersistence) {
        synchronized(lock) {
            persistence = storage
            activeAccountKey = null
            activeSnapshot = SpotifyLibrarySnapshot()
        }
    }

    fun playlists(accountKey: String): SpotifyLibraryCachedValue<List<SpotifyPlaylist>>? =
        synchronized(lock) {
            if (accountKey.isBlank()) return@synchronized null
            stateLocked(accountKey).playlists
        }

    fun tracks(
        accountKey: String,
        playlistId: String,
    ): SpotifyLibraryCachedValue<List<SpotifyTrack>>? = synchronized(lock) {
        if (accountKey.isBlank() || playlistId.isBlank()) return@synchronized null
        val current = stateLocked(accountKey)
        val entries = LinkedHashMap(current.tracksByPlaylist)
        val hit = entries.remove(playlistId) ?: return@synchronized null
        // Refresh in-memory LRU order. The next snapshot write persists it.
        entries[playlistId] = hit
        activeSnapshot = current.copy(tracksByPlaylist = entries)
        hit
    }

    fun putPlaylists(accountKey: String, playlists: List<SpotifyPlaylist>) {
        if (accountKey.isBlank()) return
        synchronized(lock) {
            val current = stateLocked(accountKey)
            activeSnapshot = current.copy(
                playlists = SpotifyLibraryCachedValue(playlists.toList(), clock()),
            )
            persistLocked(accountKey)
        }
    }

    fun putTracks(accountKey: String, playlistId: String, tracks: List<SpotifyTrack>) {
        if (accountKey.isBlank() || playlistId.isBlank()) return
        // A very large playlist is still playable, but keeping an enormous
        // snapshot would compete with the audio cache for device storage.
        if (tracks.size > MAX_TRACKS_PER_PLAYLIST) return
        synchronized(lock) {
            val current = stateLocked(accountKey)
            val entries = LinkedHashMap(current.tracksByPlaylist)
            entries.remove(playlistId)
            entries[playlistId] = SpotifyLibraryCachedValue(tracks.toList(), clock())
            while (entries.size > maxTrackPlaylists) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
            activeSnapshot = current.copy(tracksByPlaylist = entries)
            persistLocked(accountKey)
        }
    }

    private fun stateLocked(accountKey: String): SpotifyLibrarySnapshot {
        if (activeAccountKey == accountKey) return activeSnapshot
        val restored = runCatching { persistence?.load(accountKey) }.getOrNull()
        activeAccountKey = accountKey
        activeSnapshot = restored ?: SpotifyLibrarySnapshot()
        return activeSnapshot
    }

    private fun persistLocked(accountKey: String) {
        runCatching { persistence?.save(accountKey, activeSnapshot) }
    }

    companion object {
        const val DEFAULT_MAX_TRACK_PLAYLISTS = 8
        const val MAX_TRACKS_PER_PLAYLIST = 5_000
        const val PLAYLIST_REVALIDATE_AFTER_MS = 5L * 60 * 1_000
        const val TRACKS_REVALIDATE_AFTER_MS = 10L * 60 * 1_000

        fun isFresh(checkedAtMs: Long, nowMs: Long, maxAgeMs: Long): Boolean =
            checkedAtMs > 0L && nowMs >= checkedAtMs && nowMs - checkedAtMs <= maxAgeMs
    }
}
