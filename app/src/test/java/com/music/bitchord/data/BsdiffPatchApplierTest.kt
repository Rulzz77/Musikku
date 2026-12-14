package com.music.bitchord.data

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class BsdiffPatchApplierTest {

    @Test
    fun `reconstructs a small BSDIFF40 patch without loading the output as an APK`() {
        val oldBytes = "hello".toByteArray()
        val newBytes = "hello!".toByteArray()
        val oldFile = File.createTempFile("musikku-old-", ".apk")
        val patchFile = File.createTempFile("musikku-delta-", ".bsdiff")
        val outputFile = File.createTempFile("musikku-rebuilt-", ".apk")

        try {
            oldFile.writeBytes(oldBytes)
            patchFile.writeBytes(createPatch(oldBytes.size, newBytes.size))

            BsdiffPatchApplier.apply(
                oldFile = oldFile,
                patchFile = patchFile,
                outputFile = outputFile,
                expectedOutputBytes = newBytes.size.toLong(),
            )

            assertArrayEquals(newBytes, outputFile.readBytes())
        } finally {
            oldFile.delete()
            patchFile.delete()
            outputFile.delete()
        }
    }

    @Test
    fun `decodes signed BSDIFF offsets`() {
        assertEquals(0x12345678L, BsdiffPatchApplier.decodeOffset(encodeOffset(0x12345678L)))
        assertEquals(-0x12345678L, BsdiffPatchApplier.decodeOffset(encodeOffset(-0x12345678L)))
    }

    @Test(expected = IOException::class)
    fun `rejects a file without the BSDIFF40 header`() {
        val oldFile = File.createTempFile("musikku-old-", ".apk")
        val patchFile = File.createTempFile("musikku-invalid-", ".bsdiff")
        val outputFile = File.createTempFile("musikku-output-", ".apk")
        try {
            oldFile.writeBytes(byteArrayOf(1, 2, 3))
            patchFile.writeBytes(ByteArray(40) { 0x41 })
            BsdiffPatchApplier.apply(oldFile, patchFile, outputFile, 4L)
        } finally {
            oldFile.delete()
            patchFile.delete()
            outputFile.delete()
        }
    }

    private fun createPatch(oldSize: Int, newSize: Int): ByteArray {
        val control = ByteArrayOutputStream().apply {
            write(encodeOffset(oldSize.toLong()))
            write(encodeOffset((newSize - oldSize).toLong()))
            write(encodeOffset(0L))
        }.toByteArray()
        // The first oldSize bytes are unchanged, so BSDIFF stores a zero diff.
        val diff = ByteArray(oldSize)
        val extra = "!".toByteArray()
        val compressedControl = compress(control)
        val compressedDiff = compress(diff)
        val compressedExtra = compress(extra)

        return ByteArrayOutputStream().apply {
            write("BSDIFF40".toByteArray())
            write(encodeOffset(compressedControl.size.toLong()))
            write(encodeOffset(compressedDiff.size.toLong()))
            write(encodeOffset(newSize.toLong()))
            write(compressedControl)
            write(compressedDiff)
            write(compressedExtra)
        }.toByteArray()
    }

    private fun compress(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { output ->
            BZip2CompressorOutputStream(output).use { it.write(bytes) }
        }.toByteArray()

    private fun encodeOffset(value: Long): ByteArray {
        val negative = value < 0L
        var magnitude = if (negative) -value else value
        val result = ByteArray(8)
        for (index in 0..6) {
            result[index] = (magnitude and 0xffL).toByte()
            magnitude = magnitude ushr 8
        }
        result[7] = ((magnitude and 0x7fL) or if (negative) 0x80L else 0L).toByte()
        return result
    }
}
