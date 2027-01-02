package com.music.bitchord.recognition

import org.junit.Assert.assertEquals
import org.junit.Test

class ShazamSignatureGeneratorTest {
    @Test
    fun incrementalFingerprintingMatchesOneShotFingerprintAcrossUnevenChunks() {
        val samples = ByteArray(16_000 * 4 * 2)
        var noise = 12_345
        for (index in 0 until samples.size / 2) {
            noise = noise * 1_664_525 + 1_013_904_223
            val value = (noise ushr 16).toShort().toInt()
            samples[index * 2] = value.toByte()
            samples[index * 2 + 1] = (value shr 8).toByte()
        }

        val expected = ShazamSignatureGenerator.fromI16(samples)
        val session = ShazamSignatureGenerator.Session()
        var offset = 0
        val chunkSizes = intArrayOf(37, 8_191, 1_003, 4_096, 2_057)
        var chunkIndex = 0
        while (offset < samples.size) {
            val length = minOf(chunkSizes[chunkIndex % chunkSizes.size], samples.size - offset)
            session.feedI16(samples.copyOfRange(offset, offset + length))
            offset += length
            chunkIndex++
        }

        assertEquals(expected, session.encodeSignature())
        assertEquals(4_000L, session.sampleDurationMs)
    }

    @Test
    fun repeatedFingerprintingKeepsTheExpectedSignature() {
        val samples = ByteArray(16_000 * 12 * 2)
        var noise = 12_345
        for (index in 0 until samples.size / 2) {
            noise = noise * 1_664_525 + 1_013_904_223
            val value = (noise ushr 16).toShort().toInt()
            samples[index * 2] = value.toByte()
            samples[index * 2 + 1] = (value shr 8).toByte()
        }

        repeat(2) {
            val signature = ShazamSignatureGenerator.fromI16(samples)
            assertEquals(13_241, signature.length)
            assertEquals(-771_824_122, signature.hashCode())
        }
    }
}
