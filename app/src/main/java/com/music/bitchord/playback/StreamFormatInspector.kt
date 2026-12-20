@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/** Renderer-measured sample information, with trustworthy container gaps filled. */
internal data class MeasuredAudioFormat(
    val sampleRateHz: Int?,
    val channels: Int?,
    val bitDepth: Int?,
) {
    /** Decoded PCM data rate, only when all three source values are known. */
    val pcmBitrateKbps: Int?
        get() {
            val depth = bitDepth ?: return null
            val rate = sampleRateHz ?: return null
            val ch = channels ?: return null
            return (depth.toLong() * rate * ch / 1000).toInt().takeIf { it > 0 }
        }
}

private data class FlacStreamInfo(val sampleRateHz: Int, val channels: Int, val bitDepth: Int)
private const val FLAC_STREAM_INFO_BYTES = 34

/**
 * Measures one decoded stream. Renderer PCM depth wins over the file header,
 * except float output: float is only a transport container and says nothing
 * about the significant bits in the source samples.
 */
@UnstableApi
internal fun Format.measureAudioFormat(): MeasuredAudioFormat {
    val streamInfo = flacStreamInfo()
    val rendererDepth = if (pcmEncoding == C.ENCODING_PCM_FLOAT) null else pcmBitDepth(pcmEncoding)
    return MeasuredAudioFormat(
        sampleRateHz = sampleRate.takeIf { it > 0 } ?: streamInfo?.sampleRateHz,
        channels = channelCount.takeIf { it > 0 } ?: streamInfo?.channels,
        bitDepth = rendererDepth ?: streamInfo?.bitDepth,
    )
}

/** The STREAMINFO block carried in this format's initialization data, if any. */
private fun Format.flacStreamInfo(): FlacStreamInfo? {
    if (sampleMimeType != MimeTypes.AUDIO_FLAC) return null
    val data = initializationData.firstOrNull() ?: return null
    fun byteAt(i: Int) = data[i].toInt() and 0xFF
    fun headerAt(i: Int) = data.size > i + 3 &&
        (byteAt(i) and 0x7F) == 0 &&
        byteAt(i + 1) == 0 && byteAt(i + 2) == 0 && byteAt(i + 3) == FLAC_STREAM_INFO_BYTES

    // Accept the metadata block after a fLaC marker, the bare block header,
    // or the body itself. Locate it by its type and fixed 34-byte length.
    val body = when {
        data.size >= 4 && String(data, 0, 4, Charsets.US_ASCII) == "fLaC" ->
            if (headerAt(4)) 8 else 4
        headerAt(0) -> 4
        else -> 0
    }
    if (data.size < body + FLAC_STREAM_INFO_BYTES) return null
    fun at(i: Int) = byteAt(body + i)
    // STREAMINFO packs a 20-bit sample rate, 3-bit channel count and 5-bit depth.
    val sampleRate = (at(10) shl 12) or (at(11) shl 4) or (at(12) shr 4)
    val channels = ((at(12) shr 1) and 0x07) + 1
    val bitDepth = (((at(12) and 0x01) shl 4) or (at(13) shr 4)) + 1
    return FlacStreamInfo(sampleRate, channels, bitDepth).takeIf { sampleRate > 0 }
}

private fun pcmBitDepth(pcmEncoding: Int): Int? = when (pcmEncoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
    C.ENCODING_PCM_FLOAT -> 32
    else -> null
}
