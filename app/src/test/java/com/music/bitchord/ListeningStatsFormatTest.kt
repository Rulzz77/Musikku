package com.music.bitchord.data.stats

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ListeningStatsFormatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun olderTrackEntriesDecodeWithNewPlaybackFieldsDefaulted() {
        val legacy = """
            {
              "id": "legacy-video",
              "title": "Legacy song",
              "artist": "Artist",
              "ms": 120000,
              "plays": 2,
              "last": 1700000000000
            }
        """.trimIndent()

        val restored = json.decodeFromString<TrackEntry>(legacy)

        assertEquals("legacy-video", restored.id)
        assertNull(restored.releaseYear)
        assertNull(restored.downloadFormat)
        assertNull(restored.trackNumber)
        assertFalse(restored.isPodcastEpisode)
    }

    @Test
    fun legacyTrackAppearsOnItsStoredLastPlayedDate() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 12, 5)
        val lastPlayedAt = date.atTime(19, 30).atZone(zone).toInstant().toEpochMilli()
        val legacy = TrackEntry(
            id = "legacy-video",
            title = "Legacy song",
            artist = "Artist",
            ms = 720_000,
            plays = 8,
            last = lastPlayedAt,
        )

        val days = buildRecentListeningDays(listOf(legacy), zoneId = zone)

        assertEquals(1, days.size)
        assertEquals(date, days.single().date)
        assertTrue(days.single().hasLegacyLastPlayedEntries)
        assertEquals(1, days.single().songs.single().plays)
        assertEquals(0L, days.single().songs.single().ms)
    }

    @Test
    fun recentHistoryUsesExactDayTotalsWhenTheyExist() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 12, 4)
        val exact = TrackEntry(
            id = "dated-video",
            title = "Dated song",
            artist = "Artist",
            ms = 900_000,
            plays = 12,
            last = date.atTime(20, 0).atZone(zone).toInstant().toEpochMilli(),
            days = mutableMapOf(date.toString() to DayStats(ms = 60_000, plays = 2)),
        )

        val days = buildRecentListeningDays(listOf(exact), zoneId = zone)

        assertEquals(date, days.single().date)
        assertFalse(days.single().hasLegacyLastPlayedEntries)
        assertEquals(2, days.single().songs.single().plays)
        assertEquals(60_000L, days.single().songs.single().ms)
    }

    @Test
    fun playbackMetadataSurvivesListeningBucketSerialization() {
        val original = TrackEntry(
            id = "local-podcast-episode",
            title = "Episode",
            artist = "Podcast",
            releaseYear = 2021,
            localUri = "content://media/external/audio/media/88",
            localPath = "/storage/emulated/0/Podcasts/episode.m4a",
            sourceQuality = "LOSSLESS",
            sourceHiRes = true,
            isExplicit = false,
            downloadFormat = "FLAC",
            trackNumber = 7,
            isPodcastEpisode = true,
            ms = 360_000,
            plays = 1,
            last = 1_700_000_000_000,
        )

        val encoded = json.encodeToString(TrackEntry.serializer(), original)
        val restored = json.decodeFromString<TrackEntry>(encoded)

        assertEquals(original.releaseYear, restored.releaseYear)
        assertEquals(original.localUri, restored.localUri)
        assertEquals(original.localPath, restored.localPath)
        assertEquals(original.sourceQuality, restored.sourceQuality)
        assertEquals(original.downloadFormat, restored.downloadFormat)
        assertEquals(original.trackNumber, restored.trackNumber)
        assertTrue(restored.isPodcastEpisode)
    }
}
