package com.music.bitchord.data

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Applies the classic BSDIFF40 format used by the release workflow.
 *
 * The three bzip2 streams are bounded independently and output is written in
 * chunks, so patching a 70+ MB APK does not require loading either APK in RAM.
 */
internal object BsdiffPatchApplier {
    private const val HEADER_SIZE = 32L
    private const val MAX_OUTPUT_SIZE = 512L * 1024L * 1024L
    private const val MAX_CONTROL_RECORDS = 1_000_000L
    private const val BUFFER_SIZE = 64 * 1024

    fun apply(
        oldFile: File,
        patchFile: File,
        outputFile: File,
        expectedOutputBytes: Long,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        if (!oldFile.isFile || !oldFile.canRead()) {
            throw IOException("APK versi lama tidak dapat dibaca.")
        }
        if (!patchFile.isFile || patchFile.length() <= HEADER_SIZE || patchFile.length() > MAX_OUTPUT_SIZE) {
            throw IOException("File delta tidak lengkap atau terlalu besar.")
        }
        if (oldFile.length() > MAX_OUTPUT_SIZE) {
            throw IOException("APK versi lama melebihi batas rekonstruksi.")
        }
        if (expectedOutputBytes <= 0L || expectedOutputBytes > MAX_OUTPUT_SIZE) {
            throw IOException("Ukuran APK hasil rekonstruksi tidak valid.")
        }

        val patchLength = patchFile.length()
        val header = ByteArray(HEADER_SIZE.toInt())
        RandomAccessFile(patchFile, "r").use { patch ->
            patch.readFully(header)
        }
        if (!header.copyOfRange(0, 8).contentEquals("BSDIFF40".toByteArray(StandardCharsets.US_ASCII))) {
            throw IOException("Format file delta tidak dikenali.")
        }

        val controlLength = decodeOffset(header, 8)
        val diffLength = decodeOffset(header, 16)
        val outputLength = decodeOffset(header, 24)
        val payloadLength = patchLength - HEADER_SIZE
        if (
            controlLength <= 0L ||
            diffLength <= 0L ||
            controlLength > payloadLength ||
            diffLength > payloadLength - controlLength ||
            outputLength != expectedOutputBytes
        ) {
            throw IOException("Header file delta rusak atau tidak cocok.")
        }
        val extraLength = payloadLength - controlLength - diffLength
        if (extraLength <= 0L) {
            throw IOException("Data delta tidak lengkap.")
        }

        val controlStart = HEADER_SIZE
        val diffStart = controlStart + controlLength
        val extraStart = diffStart + diffLength
        val oldLength = oldFile.length()
        val diffBuffer = ByteArray(BUFFER_SIZE)
        val oldBuffer = ByteArray(BUFFER_SIZE)

        outputFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Folder sementara pembaruan tidak dapat dibuat.")
            }
        }
        if (outputFile.exists() && !outputFile.delete()) {
            throw IOException("File sementara lama tidak dapat dibersihkan.")
        }

        try {
            openBzip2Segment(patchFile, controlStart, controlLength).use { control ->
                openBzip2Segment(patchFile, diffStart, diffLength).use { diff ->
                    openBzip2Segment(patchFile, extraStart, extraLength).use { extra ->
                        RandomAccessFile(oldFile, "r").use { old ->
                            FileOutputStream(outputFile).use { output ->
                                var oldPosition = 0L
                                var newPosition = 0L
                                var controlRecords = 0L

                                while (newPosition < outputLength) {
                                    controlRecords++
                                    if (controlRecords > MAX_CONTROL_RECORDS) {
                                        throw IOException("Instruksi delta terlalu banyak.")
                                    }
                                    val diffBytes = readOffset(control)
                                    val extraBytes = readOffset(control)
                                    val seekBytes = readOffset(control)
                                    if (
                                        diffBytes < 0L ||
                                        extraBytes < 0L ||
                                        diffBytes > outputLength - newPosition ||
                                        extraBytes > outputLength - newPosition - diffBytes
                                    ) {
                                        throw IOException("Instruksi delta memiliki ukuran yang tidak valid.")
                                    }
                                    var remaining = diffBytes
                                    while (remaining > 0L) {
                                        val count = minOf(BUFFER_SIZE.toLong(), remaining).toInt()
                                        readFully(diff, diffBuffer, count)

                                        // bspatch treats old bytes outside the source APK as zero.
                                        // This is required for valid BSDIFF patches with negative
                                        // or beyond-EOF old positions.
                                        oldBuffer.fill(0.toByte(), 0, count)
                                        val oldBlockStart = oldPosition
                                        val oldBlockEnd = try {
                                            Math.addExact(oldBlockStart, count.toLong())
                                        } catch (error: ArithmeticException) {
                                            throw IOException("Posisi data delta melampaui batas.", error)
                                        }
                                        val validOldStart = maxOf(oldBlockStart, 0L)
                                        val validOldEnd = minOf(oldBlockEnd, oldLength)
                                        if (validOldEnd > validOldStart) {
                                            val destinationOffset = (validOldStart - oldBlockStart).toInt()
                                            val validCount = (validOldEnd - validOldStart).toInt()
                                            old.seek(validOldStart)
                                            old.readFully(oldBuffer, destinationOffset, validCount)
                                        }
                                        for (index in 0 until count) {
                                            diffBuffer[index] = (diffBuffer[index].toInt() + oldBuffer[index].toInt()).toByte()
                                        }
                                        output.write(diffBuffer, 0, count)
                                        oldPosition = oldBlockEnd
                                        newPosition += count
                                        remaining -= count
                                        onProgress?.invoke(newPosition, outputLength)
                                    }

                                    remaining = extraBytes
                                    while (remaining > 0L) {
                                        val count = minOf(BUFFER_SIZE.toLong(), remaining).toInt()
                                        readFully(extra, diffBuffer, count)
                                        output.write(diffBuffer, 0, count)
                                        newPosition += count
                                        remaining -= count
                                        onProgress?.invoke(newPosition, outputLength)
                                    }

                                    oldPosition = try {
                                        Math.addExact(oldPosition, seekBytes)
                                    } catch (error: ArithmeticException) {
                                        throw IOException("Posisi delta melampaui batas.", error)
                                    }
                                }

                                output.flush()
                                output.fd.sync()
                            }
                        }

                        if (control.read() != -1 || diff.read() != -1 || extra.read() != -1) {
                            throw IOException("File delta berisi data tambahan yang tidak diharapkan.")
                        }
                    }
                }
            }
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }

    internal fun decodeOffset(bytes: ByteArray, offset: Int = 0): Long {
        if (offset < 0 || offset + 8 > bytes.size) {
            throw IOException("Nilai offset delta tidak lengkap.")
        }
        // BSDIFF40 stores a little-endian 64-bit sign-magnitude value;
        // the high bit of byte 7 is the sign and the remaining 7 bits are data.
        var magnitude = bytes[offset + 7].toLong() and 0x7fL
        for (index in 6 downTo 0) {
            val value = bytes[offset + index].toLong() and 0xffL
            if (magnitude > (Long.MAX_VALUE - value) / 256L) {
                throw IOException("Nilai offset delta terlalu besar.")
            }
            magnitude = magnitude * 256L + value
        }
        return if ((bytes[offset + 7].toInt() and 0x80) != 0) -magnitude else magnitude
    }

    private fun readOffset(input: InputStream): Long {
        val bytes = ByteArray(8)
        readFully(input, bytes, bytes.size)
        return decodeOffset(bytes)
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val count = input.read(buffer, offset, length - offset)
            if (count < 0) throw IOException("Data delta terpotong.")
            if (count == 0) {
                val single = input.read()
                if (single < 0) throw IOException("Data delta terpotong.")
                buffer[offset++] = single.toByte()
            } else {
                offset += count
            }
        }
    }

    private fun openBzip2Segment(file: File, start: Long, length: Long): BZip2CompressorInputStream {
        val input = FileInputStream(file)
        try {
            var skipped = 0L
            while (skipped < start) {
                val count = input.skip(start - skipped)
                if (count > 0L) {
                    skipped += count
                } else {
                    if (input.read() < 0) throw IOException("Segmen delta tidak lengkap.")
                    skipped++
                }
            }
            return BZip2CompressorInputStream(LimitedInputStream(input, length), false)
        } catch (error: Exception) {
            input.close()
            throw error
        }
    }

    private class LimitedInputStream(
        input: InputStream,
        limit: Long,
    ) : FilterInputStream(input) {
        private var remaining = limit

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = super.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0L) return -1
            if (length == 0) return 0
            val allowed = minOf(length.toLong(), remaining).toInt()
            val count = super.read(buffer, offset, allowed)
            if (count > 0) remaining -= count
            return count
        }
    }
}
