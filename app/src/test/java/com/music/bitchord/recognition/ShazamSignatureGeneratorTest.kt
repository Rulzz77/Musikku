package com.music.bitchord.recognition

import org.junit.Assert.assertEquals
import org.junit.Test

class ShazamSignatureGeneratorTest {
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
