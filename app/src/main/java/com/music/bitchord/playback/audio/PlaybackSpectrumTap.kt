package com.music.bitchord.playback.audio

import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Read-only spectrum sampler attached to MusikKu's audible PCM path.
 *
 * It publishes a midrange-energy envelope as a timing signal for lyric alignment.
 * This is a frequency-band heuristic, not source separation: instruments can
 * contribute energy too. It never mutates or retains the supplied audio block.
 *
 * The FFT runs only while explicitly enabled by an Auto-Sync attempt and is
 * throttled to keep the audio-thread work bounded.
 */
internal object PlaybackSpectrumTap {
    private const val FFT_SIZE = 512
    private const val STALE_MS = 400L
    private const val MIN_FFT_INTERVAL_MS = 25L
    private const val MIN_BAND_HZ = 250f
    private const val MAX_BAND_HZ = 4_000f
    private val INV_LOG_SCALE = 1f / ln(19f)

    @Volatile
    private var enabled = false

    @Volatile
    private var lastUpdateMs = 0L

    @Volatile
    private var publishedMidrangeEnergy = -1f

    private val ring = FloatArray(FFT_SIZE)
    private var ringPos = 0
    private val real = FloatArray(FFT_SIZE)
    private val imag = FloatArray(FFT_SIZE)
    private val hann = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    fun setEnabled(value: Boolean) {
        if (value) {
            publishedMidrangeEnergy = -1f
            lastUpdateMs = 0L
        }
        enabled = value
    }

    /** Called after DSP from the active, audible PrecisionAudioSink only. */
    fun observe(block: AudioBlock, sampleRate: Int) {
        if (!enabled || block.frameCount <= 0 || sampleRate <= 0) return

        val samples = block.samples
        val channels = block.channelCount.coerceAtLeast(1)
        val frames = block.frameCount
        var sampleIndex = 0

        // Downmix into a fixed-size circular window without allocating.
        for (frame in 0 until frames) {
            var sum = 0f
            for (channel in 0 until channels) {
                if (sampleIndex >= samples.size) return
                sum += samples[sampleIndex++]
            }
            ring[ringPos] = sum / channels
            ringPos = (ringPos + 1) and (FFT_SIZE - 1)
        }

        val now = SystemClock.uptimeMillis()
        if (now - lastUpdateMs < MIN_FFT_INTERVAL_MS) return

        var readPos = ringPos
        for (i in 0 until FFT_SIZE) {
            real[i] = ring[readPos] * hann[i]
            imag[i] = 0f
            readPos = (readPos + 1) and (FFT_SIZE - 1)
        }

        fft512(real, imag)

        val hzPerBin = sampleRate.toFloat() / FFT_SIZE
        val lowBin = ceil(MIN_BAND_HZ / hzPerBin).toInt().coerceAtLeast(1)
        val highBin = floor(MAX_BAND_HZ / hzPerBin).toInt().coerceAtMost(FFT_SIZE / 2 - 1)
        if (highBin < lowBin) return

        var power = 0.0
        var bins = 0
        for (bin in lowBin..highBin) {
            val re = real[bin]
            val im = imag[bin]
            power += re * re + im * im
            bins++
        }

        val magnitude = sqrt(power / bins).toFloat() * (4f / FFT_SIZE)
        publishedMidrangeEnergy = (ln(1f + magnitude * 18f) * INV_LOG_SCALE).coerceIn(0f, 1f)
        lastUpdateMs = now
    }

    /** Returns -1 when sampling is disabled or the last audio block is stale. */
    fun readMidrangeEnergy(): Float {
        if (!enabled || SystemClock.uptimeMillis() - lastUpdateMs > STALE_MS) return -1f
        return publishedMidrangeEnergy
    }

    private fun fft512(re: FloatArray, im: FloatArray) {
        val n = FFT_SIZE
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val angle = -2.0 * PI / len
            val wLenR = cos(angle).toFloat()
            val wLenI = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until halfLen) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + halfLen] * wR - im[i + k + halfLen] * wI
                    val vI = re[i + k + halfLen] * wI + im[i + k + halfLen] * wR
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + halfLen] = uR - vR
                    im[i + k + halfLen] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len *= 2
        }
    }
}
