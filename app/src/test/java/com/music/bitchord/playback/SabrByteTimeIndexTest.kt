package com.music.bitchord.playback

import com.metrolist.innertubex.sabr.SabrChunk
import org.junit.Assert.assertEquals
import org.junit.Test

class SabrByteTimeIndexTest {

    @Test
    fun seekUsesLatestKnownSegmentAtOrBeforeBytePosition() {
        val id = "sabr-index-seek-test"
        SabrByteTimeIndex.clear(id)

        SabrByteTimeIndex.record(
            id,
            SabrChunk(
                data = byteArrayOf(1, 2, 3),
                startRange = 0L,
                isInitialization = true,
                sequenceNumber = null,
                startMs = 0L,
                durationMs = 0L,
            ),
        )
        SabrByteTimeIndex.record(
            id,
            SabrChunk(
                data = byteArrayOf(4, 5, 6),
                startRange = 4096L,
                isInitialization = false,
                sequenceNumber = 1,
                startMs = 1_250L,
                durationMs = 1_000L,
            ),
        )
        SabrByteTimeIndex.record(
            id,
            SabrChunk(
                data = byteArrayOf(7, 8, 9),
                startRange = 8192L,
                isInitialization = false,
                sequenceNumber = 2,
                startMs = 2_250L,
                durationMs = 1_000L,
            ),
        )

        assertEquals(0L, SabrByteTimeIndex.startMs(id, 2048L))
        assertEquals(1_250L, SabrByteTimeIndex.startMs(id, 7000L))
        assertEquals(2_250L, SabrByteTimeIndex.startMs(id, 8192L))

        SabrByteTimeIndex.clear(id)
    }

    @Test
    fun clearDropsOldByteToTimeMappings() {
        val id = "sabr-index-clear-test"
        SabrByteTimeIndex.clear(id)
        SabrByteTimeIndex.record(
            id,
            SabrChunk(
                data = byteArrayOf(1),
                startRange = 1024L,
                isInitialization = false,
                sequenceNumber = 1,
                startMs = 500L,
                durationMs = 750L,
            ),
        )

        assertEquals(500L, SabrByteTimeIndex.startMs(id, 1024L))
        SabrByteTimeIndex.clear(id)
        assertEquals(0L, SabrByteTimeIndex.startMs(id, 1024L))
    }
}
