package com.music.bitchord.playback

import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PartyPersonalQueueStashTest {

    private lateinit var fakePrefs: FakeSharedPreferences

    @Before
    fun setUp() {
        fakePrefs = FakeSharedPreferences()
        PartyPersonalQueueStash.initForTesting(fakePrefs)
        LastPlayed.initForTesting(fakePrefs)
    }

    @Test
    fun testStashAndLoad() {
        assertFalse(PartyPersonalQueueStash.hasStash())
        assertNull(PartyPersonalQueueStash.load())

        val songs = listOf(
            Song(videoId = "vid1", title = "Song 1", artist = "Artist 1", thumbnailUrl = "url1"),
            Song(videoId = "vid2", title = "Song 2", artist = "Artist 2", thumbnailUrl = "url2"),
            Song(videoId = "vid3", title = "Song 3", artist = "Artist 3", thumbnailUrl = "url3"),
        )

        PartyPersonalQueueStash.stash(
            songs = songs,
            index = 1,
            positionMs = 45000L,
            wasPlaying = true,
        )

        assertTrue(PartyPersonalQueueStash.hasStash())
        val snapshot = PartyPersonalQueueStash.load()
        assertNotNull(snapshot)
        assertEquals(3, snapshot!!.songs.size)
        assertEquals("vid1", snapshot.songs[0].videoId)
        assertEquals("vid2", snapshot.songs[1].videoId)
        assertEquals("vid3", snapshot.songs[2].videoId)
        assertEquals(1, snapshot.index)
        assertEquals(45000L, snapshot.positionMs)
        assertTrue(snapshot.wasPlaying)
    }

    @Test
    fun testClearRemovesStash() {
        val songs = listOf(
            Song(videoId = "vid1", title = "Song 1", artist = "Artist 1", thumbnailUrl = null),
        )
        PartyPersonalQueueStash.stash(songs, index = 0, positionMs = 1200L, wasPlaying = false)
        assertTrue(PartyPersonalQueueStash.hasStash())

        PartyPersonalQueueStash.clear()
        assertFalse(PartyPersonalQueueStash.hasStash())
        assertNull(PartyPersonalQueueStash.load())
    }

    @Test
    fun testEmptySongsDoesNotStash() {
        PartyPersonalQueueStash.stash(emptyList(), index = 0, positionMs = 0L, wasPlaying = false)
        assertFalse(PartyPersonalQueueStash.hasStash())
        assertNull(PartyPersonalQueueStash.load())
    }

    @Test
    fun testIndexClamping() {
        val songs = listOf(
            Song(videoId = "vid1", title = "Song 1", artist = "Artist 1", thumbnailUrl = null),
            Song(videoId = "vid2", title = "Song 2", artist = "Artist 2", thumbnailUrl = null),
        )
        PartyPersonalQueueStash.stash(songs, index = 99, positionMs = 0L, wasPlaying = false)
        val snapshot = PartyPersonalQueueStash.load()
        assertNotNull(snapshot)
        assertEquals(1, snapshot!!.index) // Clamped to last index
    }

    @Test
    fun testMidAlbumPartyEntryStashesFullContextAndRestoresOnExit() {
        val albumSongs = List(15) { i ->
            Song(
                videoId = "track-$i",
                title = "Song $i",
                artist = "Artist",
                thumbnailUrl = null,
                albumName = "Album 1",
            )
        }

        // Host was playing track #4 (index 4) with 30s elapsed
        PartyPersonalQueueStash.stash(
            songs = albumSongs,
            index = 4,
            positionMs = 30000L,
            wasPlaying = true,
        )

        // When leaving party, stash should restore all 15 tracks at index 4
        val restored = PartyPersonalQueueStash.load()
        assertNotNull(restored)
        assertEquals(15, restored!!.songs.size)
        assertEquals(4, restored.index)
        assertEquals("track-4", restored.songs[restored.index].videoId)
        assertEquals(30000L, restored.positionMs)
        assertTrue(restored.wasPlaying)

        // Clear after restoring
        PartyPersonalQueueStash.clear()
        assertFalse(PartyPersonalQueueStash.hasStash())
    }

    @Test
    fun testJoinerPersonalQueueStashedAndRestoredOnExit() {
        val joinerPersonalQueue = listOf(
            Song(videoId = "personal-1", title = "P1", artist = "Artist", thumbnailUrl = null),
            Song(videoId = "personal-2", title = "P2", artist = "Artist", thumbnailUrl = null),
        )

        PartyPersonalQueueStash.stash(
            songs = joinerPersonalQueue,
            index = 0,
            positionMs = 15000L,
            wasPlaying = false,
        )

        val restored = PartyPersonalQueueStash.load()
        assertNotNull(restored)
        assertEquals(2, restored!!.songs.size)
        assertEquals("personal-1", restored.songs[0].videoId)
        assertEquals(15000L, restored.positionMs)
        assertFalse(restored.wasPlaying)
    }

    @Test
    fun testPersonalSnapshotSurvivesServiceRestartWhilePartyIsActive() {
        val personalSongs = listOf(
            Song(videoId = "personal-1", title = "Personal 1", artist = "Artist", thumbnailUrl = null),
            Song(videoId = "personal-2", title = "Personal 2", artist = "Artist", thumbnailUrl = null),
            Song(videoId = "personal-3", title = "Personal 3", artist = "Artist", thumbnailUrl = null),
        )
        val partySongs = listOf(
            Song(videoId = "party-1", title = "Party 1", artist = "Artist", thumbnailUrl = null),
        )

        PartyPersonalQueueStash.stash(
            songs = personalSongs,
            index = 2,
            positionMs = 73500L,
            wasPlaying = true,
        )

        // PlaybackService may be recreated while the party remains connected.
        val restoredForStartup = PartyPersonalQueueStash.loadForServiceStart(isInParty = true)
        assertNotNull(restoredForStartup)
        assertTrue(PartyPersonalQueueStash.hasStash())

        // PartySync's initial state must not replace the original personal
        // position with the party timeline (which can still be at position 0).
        assertFalse(
            PartyPersonalQueueStash.stashIfAbsent(
                songs = partySongs,
                index = 0,
                positionMs = 0L,
                wasPlaying = true,
            ),
        )

        val afterPartySync = PartyPersonalQueueStash.load()
        assertNotNull(afterPartySync)
        assertEquals("personal-3", afterPartySync!!.songs[afterPartySync.index].videoId)
        assertEquals(2, afterPartySync.index)
        assertEquals(73500L, afterPartySync.positionMs)
        assertTrue(afterPartySync.wasPlaying)
    }

    @Test
    fun testUnpreparedPlayerUsesDurableLastPlayedPosition() {
        val songs = listOf(
            Song(videoId = "personal-1", title = "Personal 1", artist = "Artist", thumbnailUrl = null),
            Song(videoId = "personal-2", title = "Personal 2", artist = "Artist", thumbnailUrl = null),
            Song(videoId = "personal-3", title = "Personal 3", artist = "Artist", thumbnailUrl = null),
        )
        val lastPlayed = LastPlayed.Snapshot(songs, index = 2, positionMs = 91000L)

        assertTrue(PartyPersonalQueueStash.stashFromLastPlayed(lastPlayed))

        val restored = PartyPersonalQueueStash.load()
        assertNotNull(restored)
        assertEquals("personal-3", restored!!.songs[restored.index].videoId)
        assertEquals(2, restored.index)
        assertEquals(91000L, restored.positionMs)
    }

    @Test
    fun testFirstPartyStashSavePreservesCorruptSnapshotBeforeReplacingIt() {
        val damaged = """{"tracks":"""
        fakePrefs.edit().putString("stashed_queue", damaged).commit()

        PartyPersonalQueueStash.stash(
            songs = listOf(Song(videoId = "fresh-personal", title = "Fresh", artist = "Artist", thumbnailUrl = null)),
            index = 0,
            positionMs = 5_000L,
            wasPlaying = false,
        )

        assertEquals(damaged, fakePrefs.getString("stashed_queue.recovery.1", null))
        assertEquals("fresh-personal", PartyPersonalQueueStash.load()?.songs?.single()?.videoId)
    }

    @Test
    fun testCorruptPartyStashIsPreservedAndNotReplacedWhenRecoveryIsFull() {
        val damaged = """{"tracks":"""
        fakePrefs.edit()
            .putString("stashed_queue", damaged)
            .putString("stashed_queue.recovery.1", "older-1")
            .putString("stashed_queue.recovery.2", "older-2")
            .putString("stashed_queue.recovery.3", "older-3")
            .putString("stashed_queue.recovery.4", "older-4")
            .putString("stashed_queue.recovery.5", "older-5")
            .commit()

        assertNull(PartyPersonalQueueStash.load())
        assertTrue(PartyPersonalQueueStash.hasStash())

        PartyPersonalQueueStash.stash(
            songs = listOf(Song(videoId = "new", title = "New", artist = "Artist", thumbnailUrl = null)),
            index = 0,
            positionMs = 0L,
            wasPlaying = false,
        )

        assertEquals(damaged, fakePrefs.getString("stashed_queue", null))
    }

    @Test
    fun testCorruptLastPlayedQueueIsSavedBeforeNewQueueCanReplaceIt() {
        val damaged = """{"tracks":"""
        fakePrefs.edit().putString("queue", damaged).commit()

        assertNull(LastPlayed.load())
        assertEquals(damaged, fakePrefs.getString("queue.recovery.1", null))

        val replacement = listOf(
            Song(videoId = "new-1", title = "New 1", artist = "Artist", thumbnailUrl = null),
        )
        LastPlayed.saveQueueImmediately(replacement, index = 0, positionMs = 9_000L)

        assertEquals(damaged, fakePrefs.getString("queue.recovery.1", null))
        assertEquals("new-1", LastPlayed.load()?.songs?.single()?.videoId)
        assertEquals(9_000L, LastPlayed.load()?.positionMs)
    }

    @Test
    fun testCorruptLastPlayedQueueRemainsUntouchedWhenRecoverySlotsAreFull() {
        val damaged = """{"tracks":"""
        val edit = fakePrefs.edit().putString("queue", damaged)
        for (index in 1..5) edit.putString("queue.recovery.$index", "older-$index")
        edit.commit()

        assertNull(LastPlayed.load())
        LastPlayed.saveQueueImmediately(
            listOf(Song(videoId = "new", title = "New", artist = "Artist", thumbnailUrl = null)),
            index = 0,
            positionMs = 1_000L,
        )

        assertEquals(damaged, fakePrefs.getString("queue", null))
    }

    @Test
    fun testFirstPlaybackQueueSaveChecksCorruptSnapshotBeforeReplacingIt() {
        val damaged = """{"tracks":"""
        fakePrefs.edit().putString("queue", damaged).commit()

        LastPlayed.saveQueueImmediately(
            listOf(Song(videoId = "fresh", title = "Fresh", artist = "Artist", thumbnailUrl = null)),
            index = 0,
            positionMs = 2_500L,
        )

        assertEquals(damaged, fakePrefs.getString("queue.recovery.1", null))
        assertEquals("fresh", LastPlayed.load()?.songs?.single()?.videoId)
    }

    @Test
    fun testServiceStartOutsidePartyConsumesPersonalSnapshotOnce() {
        val songs = listOf(
            Song(videoId = "personal-1", title = "Personal 1", artist = "Artist", thumbnailUrl = null),
        )
        PartyPersonalQueueStash.stash(songs, index = 0, positionMs = 42000L, wasPlaying = true)

        val restored = PartyPersonalQueueStash.loadForServiceStart(isInParty = false)

        assertNotNull(restored)
        assertEquals(42000L, restored!!.positionMs)
        assertFalse(PartyPersonalQueueStash.hasStash())
        assertNull(PartyPersonalQueueStash.load())
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            data[key] as? Set<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Number)?.toInt() ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Number)?.toLong() ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Number)?.toFloat() ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(this)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        private class FakeEditor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor {
                if (key != null) pending[key] = values
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removed.add(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) {
                    prefs.data.clear()
                }
                for (key in removed) {
                    prefs.data.remove(key)
                }
                prefs.data.putAll(pending)
            }
        }
    }
}
