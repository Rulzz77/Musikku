package com.music.bitchord.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer

/**
 * Keeps the position-driven AutoMix fade clock fresh without changing the audio sink.
 * Media3 can sleep for a long time while a full buffer is queued. On some Bluetooth
 * routes that lets the controller's position extrapolation expire, making the visual
 * transition pause and catch up. Limit wakeups only while an AutoMix blend is active.
 */
@UnstableApi
internal class AutoMixAudioClockRenderer(
    renderer: Renderer,
    private val needsClock: () -> Boolean,
) : ForwardingRenderer(renderer) {
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long {
        val delayUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
        return if (delayUs > MAX_DELAY_US && state == Renderer.STATE_STARTED && needsClock()) {
            MAX_DELAY_US
        } else delayUs
    }

    private companion object {
        const val MAX_DELAY_US = 30_000L
    }
}
