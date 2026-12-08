package com.music.bitchord.data.spotify

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyImportMatchCacheTest {

    @Test
    fun refusesToTreatAnUnreadableManualMatchStoreAsBackupSafe() {
        val cache = SpotifyImportMatchCache()
        cache.attachPersistence(
            object : SpotifyImportMatchCachePersistence {
                override fun load(): List<SpotifyImportCachedMatch> = emptyList()
                override fun save(entries: List<SpotifyImportCachedMatch>) = Unit
                override fun isReadable(): Boolean = false
            },
        )

        assertTrue(cache.hasUnreadablePersistence())
    }

    @Test
    fun storesAndReturnsConfirmedMatchBySpotifyId() {
        val cache = SpotifyImportMatchCache()
        val song = song("yt-one")

        cache.put("spotify-one", song)

        assertEquals(song, cache.get("spotify-one"))
    }

    @Test
    fun doesNotCacheBlankSpotifyIdsOrBlankVideoIds() {
        val cache = SpotifyImportMatchCache()

        cache.put(null, song("yt-one"))
        cache.put("   ", song("yt-two"))
        cache.put("spotify-three", song(" "))

        assertNull(cache.get(null))
        assertNull(cache.get(" "))
        assertNull(cache.get("spotify-three"))
        assertEquals(0, cache.size())
    }

    @Test
    fun keepsDifferentLanguageMatchesSeparateAndNormalizesNoPreference() {
        val cache = SpotifyImportMatchCache()
        val defaultSong = song("yt-default")
        val englishSong = song("yt-english")

        cache.put("spotify-one", defaultSong, "No Preference")
        cache.put("spotify-one", englishSong, "English")

        assertEquals(defaultSong, cache.get("spotify-one"))
        assertEquals(defaultSong, cache.get("spotify-one", "Multilingual"))
        assertEquals(englishSong, cache.get("spotify-one", "english"))
    }

    @Test
    fun manualDecisionWinsOverLaterAutomaticMatchAndIsExportedSeparately() {
        val storage = MemoryPersistence()
        val cache = SpotifyImportMatchCache()
        cache.attachPersistence(storage)
        val automatic = song("yt-automatic")
        val manual = song("yt-manual")

        cache.put("spotify-one", automatic)
        cache.put("spotify-one", manual, manual = true)
        cache.put("spotify-one", song("yt-later-automatic"))
        cache.flush()

        assertEquals(manual, cache.get("spotify-one"))
        assertEquals(listOf("spotify-one"), cache.manualMatchesSnapshot().map { it.cacheKey })
        assertEquals(true, storage.entries.single().manual)

        val restored = SpotifyImportMatchCache()
        restored.attachPersistence(storage)
        assertEquals(manual, restored.get("spotify-one"))
        assertEquals("yt-manual", restored.manualMatchesSnapshot().single().song.videoId)
    }

    @Test
    fun restoringManualMatchesMergesWithoutOverwritingExistingManualChoices() {
        val cache = SpotifyImportMatchCache()
        val local = song("yt-local-manual")
        val imported = song("yt-imported-manual")
        val newImported = song("yt-new-manual")
        cache.put("spotify-one", local, manual = true)
        cache.put("spotify-two", song("yt-auto"))

        cache.restoreManualMatches(
            listOf(
                SpotifyImportCachedMatch("spotify-one", imported, manual = true),
                SpotifyImportCachedMatch("spotify-two", newImported, manual = true),
            ),
            merge = true,
        )

        assertEquals(local, cache.get("spotify-one"))
        assertEquals(newImported, cache.get("spotify-two"))
        assertEquals(setOf("spotify-one", "spotify-two"), cache.manualMatchesSnapshot().map { it.cacheKey }.toSet())
    }

    @Test
    fun replacingManualMatchesKeepsAutomaticCacheEntriesButRemovesOldOverrides() {
        val cache = SpotifyImportMatchCache()
        cache.put("spotify-old-manual", song("yt-old"), manual = true)
        cache.put("spotify-automatic", song("yt-auto"))

        cache.restoreManualMatches(
            listOf(SpotifyImportCachedMatch("spotify-new-manual", song("yt-new"), manual = true)),
            merge = false,
        )

        assertNull(cache.get("spotify-old-manual"))
        assertEquals("yt-auto", cache.get("spotify-automatic")?.videoId)
        assertEquals("yt-new", cache.get("spotify-new-manual")?.videoId)
        assertEquals(listOf("spotify-new-manual"), cache.manualMatchesSnapshot().map { it.cacheKey })
    }

    @Test
    fun evictsLeastRecentlyUsedEntryWhenCapacityIsExceeded() {
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        val first = song("yt-one")
        val second = song("yt-two")
        val third = song("yt-three")

        cache.put("spotify-one", first)
        cache.put("spotify-two", second)
        assertEquals(first, cache.get("spotify-one"))
        cache.put("spotify-three", third)

        assertEquals(first, cache.get("spotify-one"))
        assertNull(cache.get("spotify-two"))
        assertEquals(third, cache.get("spotify-three"))
        assertEquals(2, cache.size())
    }

    private class FakePersistence(
        var rows: List<SpotifyImportCachedMatch> = emptyList(),
        var replaceSucceeds: Boolean = true,
    ) : SpotifyImportMatchCachePersistence {
        var replacements = 0
        override fun load(): List<SpotifyImportCachedMatch> = rows
        override fun save(entries: List<SpotifyImportCachedMatch>) {
            rows = entries
        }
        override fun replace(entries: List<SpotifyImportCachedMatch>): Boolean {
            replacements++
            if (!replaceSucceeds) return false
            rows = entries
            return true
        }
    }

    @Test
    fun explicitBackupRestoreUsesReplacementPersistence() {
        val persistence = FakePersistence()
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        cache.attachPersistence(persistence)

        cache.restoreManualMatches(
            listOf(SpotifyImportCachedMatch("spotify-1", song("yt-manual"), manual = true)),
            merge = false,
        )

        assertEquals(1, persistence.replacements)
        assertEquals("yt-manual", persistence.rows.single().song.videoId)
    }

    @Test
    fun failedExplicitReplacementDoesNotReportPersistenceAsCompleted() {
        val persistence = FakePersistence(replaceSucceeds = false)
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        cache.attachPersistence(persistence)

        val result = runCatching {
            cache.restoreManualMatches(
                listOf(SpotifyImportCachedMatch("spotify-1", song("yt-manual"), manual = true)),
                merge = false,
            )
        }

        assertTrue(result.isFailure)
        assertEquals(1, persistence.replacements)
        assertTrue(persistence.rows.isEmpty())
    }

    @Test
    fun manualMatchesAreNotEvictedByLaterAutomaticImports() {
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        val manual = song("yt-manual")

        cache.put("spotify-manual", manual, manual = true)
        cache.put("spotify-auto-one", song("yt-auto-one"))
        cache.put("spotify-auto-two", song("yt-auto-two"))

        assertEquals(manual, cache.get("spotify-manual"))
        assertNull(cache.get("spotify-auto-one"))
        assertEquals("yt-auto-two", cache.get("spotify-auto-two")?.videoId)
        assertEquals(2, cache.size())
        assertEquals("yt-manual", cache.manualMatchesSnapshot().single().song.videoId)
    }

    @Test
    fun restoreDoesNotTruncateManualDecisionsAtAutomaticCacheCapacity() {
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        val incoming = (1..3).map { index ->
            SpotifyImportCachedMatch("spotify-manual-$index", song("yt-$index"), manual = true)
        }

        cache.restoreManualMatches(incoming, merge = false)

        assertEquals(3, cache.size())
        assertEquals(3, cache.manualMatchesSnapshot().size)
    }

    @Test
    fun manualMatchesMayExceedAutomaticCacheCapacityWithoutBeingDiscarded() {
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        cache.put("spotify-manual-one", song("yt-one"), manual = true)
        cache.put("spotify-manual-two", song("yt-two"), manual = true)
        cache.put("spotify-manual-three", song("yt-three"), manual = true)

        assertEquals(3, cache.size())
        assertEquals(3, cache.manualMatchesSnapshot().size)
    }

    @Test
    fun restoresConfirmedMatchesAndLanguageKeysAfterProcessRestart() {
        val storage = MemoryPersistence()
        val beforeRestart = SpotifyImportMatchCache()
        beforeRestart.attachPersistence(storage)

        val defaultSong = song("yt-default")
        val tamilSong = song("yt-tamil")
        beforeRestart.put("spotify-one", defaultSong)
        beforeRestart.put("spotify-two", tamilSong, "Tamil")
        beforeRestart.flush()

        val afterRestart = SpotifyImportMatchCache()
        afterRestart.attachPersistence(storage)

        assertEquals(defaultSong, afterRestart.get("spotify-one"))
        assertNull(afterRestart.get("spotify-two"))
        assertEquals(tamilSong, afterRestart.get("spotify-two", "tamil"))
    }

    @Test
    fun persistsTheLruOrderAndCapacityWhenRestored() {
        val storage = MemoryPersistence()
        val cache = SpotifyImportMatchCache(maxEntries = 2)
        cache.attachPersistence(storage)

        cache.put("spotify-one", song("yt-one"))
        cache.put("spotify-two", song("yt-two"))
        cache.get("spotify-one") // Make the first entry newer than the second.
        cache.put("spotify-three", song("yt-three"))
        cache.flush()

        assertEquals(listOf("spotify-one", "spotify-three"), storage.entries.map { it.cacheKey })

        val restored = SpotifyImportMatchCache(maxEntries = 2)
        restored.attachPersistence(storage)
        assertEquals("yt-one", restored.get("spotify-one")?.videoId)
        assertNull(restored.get("spotify-two"))
        assertEquals("yt-three", restored.get("spotify-three")?.videoId)
    }

    @Test
    fun checkpointsLargeImportsInBatchesAndFlushesTheRemainder() {
        val storage = MemoryPersistence()
        val cache = SpotifyImportMatchCache()
        cache.attachPersistence(storage)

        repeat(15) { index -> cache.put("spotify-$index", song("yt-$index")) }
        assertEquals(0, storage.saveCount)

        cache.put("spotify-15", song("yt-15"))
        assertEquals(1, storage.saveCount)

        cache.put("spotify-16", song("yt-16"))
        cache.flush()
        assertEquals(2, storage.saveCount)
        assertEquals(17, storage.entries.size)
    }

    private class MemoryPersistence : SpotifyImportMatchCachePersistence {
        var entries: List<SpotifyImportCachedMatch> = emptyList()
            private set
        var saveCount: Int = 0
            private set

        override fun load(): List<SpotifyImportCachedMatch> = entries

        override fun save(entries: List<SpotifyImportCachedMatch>) {
            this.entries = entries.toList()
            saveCount++
        }
    }

    private fun song(videoId: String) = Song(
        videoId = videoId,
        title = videoId,
        artist = "Test Artist",
        thumbnailUrl = null,
    )
}
