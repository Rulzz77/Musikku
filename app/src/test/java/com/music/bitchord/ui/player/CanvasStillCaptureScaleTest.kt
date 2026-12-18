package com.music.bitchord.ui.player

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasStillCaptureScaleTest {

    @Test
    fun containedPortraitSnapshotFitsBothLandscapeViewDimensions() {
        val scale = canvasStillCaptureScale(
            videoWidth = 1_080,
            videoHeight = 1_920,
            viewWidth = 420,
            viewHeight = 280,
            contained = true,
        )

        assertEquals(280f / 1_920f, scale, 0.0001f)
        assertEquals(158, (1_080 * scale).roundToInt())
        assertEquals(280, (1_920 * scale).roundToInt())
    }

    @Test
    fun croppedSnapshotStillScalesEnoughToCoverTheView() {
        val scale = canvasStillCaptureScale(
            videoWidth = 1_920,
            videoHeight = 1_080,
            viewWidth = 420,
            viewHeight = 280,
            contained = false,
        )

        assertEquals(maxOf(420f / 1_920f, 280f / 1_080f), scale, 0.0001f)
        assertTrue(1_920 * scale >= 420)
        assertTrue(1_080 * scale >= 280)
    }

    @Test
    fun captureNeverUpscalesSmallSourceAndRejectsInvalidDimensions() {
        assertEquals(
            1f,
            canvasStillCaptureScale(320, 240, 1_000, 700, contained = true),
            0f,
        )
        assertEquals(
            0f,
            canvasStillCaptureScale(0, 1_920, 420, 280, contained = true),
            0f,
        )
    }
}
