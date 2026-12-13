package com.music.bitchord.data.spotify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotifyLibrarySnapshotCacheTest {
    private class MemoryPersistence : SpotifyLibrarySnapshotPersistence {
        val snapshots = mutableMapOf<String, SpotifyLibrarySnapshot>()

        override fun load(accountKey: String): SpotifyLibrarySnapshot? = snapshots[accountKey]

        override fun save(accountKey: String, snapshot: SpotifyLibrarySnapshot): Boolean {
            snapshots[accountKey] = snapshot
            return true
        }
    }

    private fun playlist(id: String) = SpotifyPlaylist(
        id = id,
        name = "Playlist $id",
        owner = "Owner",
        imageUrl = "https://example.invalid/$id.jpg",
    )

    private fun track(id: String) = SpotifyTrack(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationMs = 180_000,
        imageUrl = null,
    )

    @Test
    fun snapshotsSurviveCacheRecreation() {
        val persistence = MemoryPersistence()
        var now = 100L
        val first = SpotifyLibrarySnapshotCache(clock = { now })
        first.installPersistence(persistence)
        first.putPlaylists("account-a", listOf(playlist("p1")))
        first.putTracks("account-a", "p1", listOf(track("t1")))

        now = 200L
        val restored = SpotifyLibrarySnapshotCache(clock = { now })
        restored.installPersistence(persistence)

        assertEquals(listOf("p1"), restored.playlists("account-a")?.value?.map { it.id })
        assertEquals(listOf("t1"), restored.tracks("account-a", "p1")?.value?.map { it.id })
        assertEquals(100L, restored.playlists("account-a")?.checkedAtMs)
        assertEquals(100L, restored.tracks("account-a", "p1")?.checkedAtMs)
    }

    @Test
    fun snapshotsAreScopedToTheSpotifyAccountKey() {
        val persistence = MemoryPersistence()
        val cache = SpotifyLibrarySnapshotCache()
        cache.installPersistence(persistence)
        cache.putPlaylists("account-a", listOf(playlist("private-a")))

        assertNull(cache.playlists("account-b"))
        assertEquals(listOf("private-a"), cache.playlists("account-a")?.value?.map { it.id })
    }

    @Test
    fun trackSnapshotsUseBoundedLeastRecentlyUsedEviction() {
        val persistence = MemoryPersistence()
        val cache = SpotifyLibrarySnapshotCache(maxTrackPlaylists = 2)
        cache.installPersistence(persistence)
        cache.putTracks("account-a", "p1", listOf(track("t1")))
        cache.putTracks("account-a", "p2", listOf(track("t2")))
        // Touch p1 so p2 becomes the least-recently-used snapshot.
        cache.tracks("account-a", "p1")
        cache.putTracks("account-a", "p3", listOf(track("t3")))

        assertEquals(listOf("t1"), cache.tracks("account-a", "p1")?.value?.map { it.id })
        assertNull(cache.tracks("account-a", "p2"))
        assertEquals(listOf("t3"), cache.tracks("account-a", "p3")?.value?.map { it.id })
        assertEquals(2, persistence.snapshots.getValue("account-a").tracksByPlaylist.size)
    }

    @Test
    fun cacheFreshnessRejectsFutureAndExpiredTimestamps() {
        assertTrue(SpotifyLibrarySnapshotCache.isFresh(900L, 1_000L, 100L))
        assertEquals(false, SpotifyLibrarySnapshotCache.isFresh(800L, 1_000L, 100L))
        assertEquals(false, SpotifyLibrarySnapshotCache.isFresh(1_001L, 1_000L, 100L))
        assertEquals(false, SpotifyLibrarySnapshotCache.isFresh(0L, 1_000L, 100L))
    }

    @Test
    fun oversizedTrackSnapshotsAreNotPersisted() {
        val persistence = MemoryPersistence()
        val cache = SpotifyLibrarySnapshotCache()
        cache.installPersistence(persistence)
        val tooMany = (1..(SpotifyLibrarySnapshotCache.MAX_TRACKS_PER_PLAYLIST + 1))
            .map { track("t$it") }

        cache.putTracks("account-a", "large", tooMany)

        assertNull(cache.tracks("account-a", "large"))
        assertTrue(persistence.snapshots.isEmpty())
    }
}
