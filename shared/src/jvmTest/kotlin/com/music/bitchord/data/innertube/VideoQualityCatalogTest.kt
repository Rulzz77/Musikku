package com.music.bitchord.data.innertube

import kotlin.test.Test
import kotlin.test.assertEquals

class VideoQualityCatalogTest {

    @Test
    fun `catalog keeps every offered resolution while Auto respects its ceiling`() {
        val catalog = catalogVideoQualities(
            candidates = listOf(360, 720, 1080, 1440, 720, 0, -1),
            maxHeight = 480,
            heightOf = { it },
        )

        assertEquals(listOf(360), catalog.candidatesWithinCap)
        assertEquals(listOf(1440, 1080, 720, 360), catalog.availableHeights)
    }

    @Test
    fun `manual ceiling makes higher available resolutions selectable`() {
        val catalog = catalogVideoQualities(
            candidates = listOf(360, 720, 1080, 1440),
            maxHeight = 1080,
            heightOf = { it },
        )

        assertEquals(listOf(1080, 720, 360), catalog.candidatesWithinCap)
        assertEquals(listOf(1440, 1080, 720, 360), catalog.availableHeights)
    }
}
