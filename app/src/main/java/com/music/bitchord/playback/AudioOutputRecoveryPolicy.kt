package com.music.bitchord.playback

/**
 * Bounded recovery for Media3 audio-output failures.
 *
 * An AudioTrack init/write failure does not prove that the selected song or
 * its cached stream bytes are bad. The first failure rebuilds the players
 * once, preserving queue position and the current output selection. A second
 * failure on the same track pauses instead of repeatedly discarding healthy
 * stream cache entries or entering a rebuild loop.
 */
internal class AudioOutputRecoveryPolicy(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Step { REBUILD_PLAYERS, PAUSE }

    private var currentMediaId: String? = null
    private var failures = 0
    private var lastFailureAtMs = 0L

    @Synchronized
    fun next(mediaId: String): Step {
        val now = clock()
        if (
            currentMediaId != mediaId ||
            (failures > 0 && now - lastFailureAtMs > QUIET_MS)
        ) {
            failures = 0
        }
        currentMediaId = mediaId
        lastFailureAtMs = now
        failures++
        return if (failures == 1) Step.REBUILD_PLAYERS else Step.PAUSE
    }

    @Synchronized
    fun reset() {
        currentMediaId = null
        failures = 0
        lastFailureAtMs = 0L
    }

    companion object {
        const val QUIET_MS = 10_000L

        /** Media3 reserves 5000..5999 for audio output / AudioTrack failures. */
        fun isOutputError(errorCode: Int): Boolean = errorCode in 5000..5999
    }
}
