package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(UnstableApi::class)
class StreamFormatInspectorTest {
    @Test
    fun `FLAC STREAMINFO fills values omitted by the renderer format`() {
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setSampleRate(0)
            .setChannelCount(0)
            .setPcmEncoding(C.ENCODING_INVALID)
            .setInitializationData(listOf(flacStreamInfo(44_100, 2, 16)))
            .build()

        val measured = format.measureAudioFormat()

        assertEquals(44_100, measured.sampleRateHz ?: -1)
        assertEquals(2, measured.channels ?: -1)
        assertEquals(16, measured.bitDepth ?: -1)
        assertEquals(1_411, measured.pcmBitrateKbps ?: -1)
    }

    @Test
    fun `renderer float output is not mistaken for a 32-bit source master`() {
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build()

        val measured = format.measureAudioFormat()

        assertEquals(48_000, measured.sampleRateHz ?: -1)
        assertEquals(2, measured.channels ?: -1)
        assertNull(measured.bitDepth)
        assertNull(measured.pcmBitrateKbps)
    }

    private fun flacStreamInfo(sampleRate: Int, channels: Int, bitDepth: Int): ByteArray {
        val block = ByteArray(8 + 34)
        block[0] = 'f'.code.toByte()
        block[1] = 'L'.code.toByte()
        block[2] = 'a'.code.toByte()
        block[3] = 'C'.code.toByte()
        block[4] = 0
        block[5] = 0
        block[6] = 0
        block[7] = 34

        // FLAC packs the 20-bit sample rate, 3-bit channel count and
        // 5-bit bit depth into a 28-bit field, not a 32-bit aligned value.
        val packed = (sampleRate.toLong() shl 8) or
            ((channels - 1).toLong() shl 5) or
            (bitDepth - 1).toLong()
        block[18] = (packed shr 20).toByte()
        block[19] = (packed shr 12).toByte()
        block[20] = (packed shr 4).toByte()
        block[21] = ((packed and 0x0F) shl 4).toByte()
        return block
    }
}
