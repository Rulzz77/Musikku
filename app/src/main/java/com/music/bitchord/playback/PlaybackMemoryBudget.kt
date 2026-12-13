package com.music.bitchord.playback

/**
 * Per-player Media3 buffer limits sized for the memory class of the device.
 *
 * MusikKu keeps two ExoPlayers alive for crossfade. A memory budget therefore
 * describes one player; the pair's soft byte target is twice this value.
 * The byte ceiling is soft so a high-bitrate stream can still make progress.
 */
internal data class PlaybackMemoryBudget(
    val targetBufferBytes: Int,
    val backBufferMs: Int,
) {
    val pairTargetBufferBytes: Long
        get() = targetBufferBytes.toLong() * PLAYER_COUNT

    companion object {
        const val MIB = 1024 * 1024
        const val PLAYER_COUNT = 2

        fun forDevice(memoryClassMb: Int, lowRamDevice: Boolean): PlaybackMemoryBudget {
            val safeMemoryClass = memoryClassMb.coerceAtLeast(1)
            val constrained = lowRamDevice || safeMemoryClass <= 192
            val tightHeap = constrained || safeMemoryClass <= 268

            return when {
                constrained -> PlaybackMemoryBudget(
                    targetBufferBytes = 5 * MIB,
                    backBufferMs = 5_000,
                )
                tightHeap -> PlaybackMemoryBudget(
                    targetBufferBytes = 6 * MIB,
                    backBufferMs = 10_000,
                )
                else -> PlaybackMemoryBudget(
                    targetBufferBytes = 8 * MIB,
                    backBufferMs = 30_000,
                )
            }
        }
    }
}
