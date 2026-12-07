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

        val oldDailyStats = json.decodeFromString<DayStats>("""{"ms": 120000, "plays": 2}""")
        assertEquals(0L, oldDailyStats.lastPlayedAt)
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
        // Old daily aggregates can use the track timestamp only when it belongs
        // to this same date; newer per-day timestamps take precedence.
        assertEquals(exact.last, days.single().songs.single().lastPlayedAt)
    }


    @Test
    fun recentHistoryOrdersSongsByLastPlaybackWithinEachDate() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 12, 4)
        val nextDate = date.plusDays(1)
        val earlierOnDate = date.atTime(8, 15).atZone(zone).toInstant().toEpochMilli()
        val laterOnDate = date.atTime(18, 45).atZone(zone).toInstant().toEpochMilli()
        val latestOverall = nextDate.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()

        // This track was played again the next day. Its global "last" must not
        // make it appear newer than the other track inside the previous date.
        val replayedNextDay = TrackEntry(
            id = "replayed-next-day",
            title = "Earlier on this date",
            artist = "Artist",
            plays = 18,
            last = latestOverall,
            days = mutableMapOf(
                date.toString() to DayStats(ms = 900_000, plays = 12, lastPlayedAt = earlierOnDate),
                nextDate.toString() to DayStats(ms = 60_000, plays = 1, lastPlayedAt = latestOverall),
            ),
        )
        val latestOnDate = TrackEntry(
            id = "latest-on-date",
            title = "Most recently played",
            artist = "Artist",
            plays = 1,
            last = laterOnDate,
            days = mutableMapOf(
                date.toString() to DayStats(ms = 60_000, plays = 1, lastPlayedAt = laterOnDate),
            ),
        )

        val day = buildRecentListeningDays(
            tracks = listOf(replayedNextDay, latestOnDate),
            zoneId = zone,
        ).first { it.date == date }

        assertEquals(
            listOf("latest-on-date", "replayed-next-day"),
            day.songs.map { it.song.videoId },
        )
        assertEquals(earlierOnDate, day.songs.last().lastPlayedAt)
    }

    @Test
    fun mergingTrackDailyStatsKeepsTheLatestPlaybackTimestamp() {
        val date = "2026-12-04"
        val earlier = 1_796_460_000_000L
        val later = earlier + 60_000L
        val merged = TrackEntry(
            id = "same-track",
            days = mutableMapOf(date to DayStats(ms = 60_000, plays = 1, lastPlayedAt = earlier)),
        )

        merged.absorb(
            TrackEntry(
                id = "same-track",
                days = mutableMapOf(date to DayStats(ms = 120_000, plays = 2, lastPlayedAt = later)),
            ),
        )

        assertEquals(180_000L, merged.days.getValue(date).ms)
        assertEquals(3, merged.days.getValue(date).plays)
        assertEquals(later, merged.days.getValue(date).lastPlayedAt)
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
            days = mutableMapOf(
                "2023-11-14" to DayStats(
                    ms = 360_000,
                    plays = 1,
                    lastPlayedAt = 1_700_000_000_000,
                ),
            ),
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
        assertEquals(
            original.days.values.single().lastPlayedAt,
            restored.days.values.single().lastPlayedAt,
        )
    }
}
