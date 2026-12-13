package com.music.bitchord.playback

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class PlaybackMemoryBudgetTest {
    @Test
    fun normalDevicesKeepTheExistingBufferBudget() {
        val budget = PlaybackMemoryBudget.forDevice(memoryClassMb = 384, lowRamDevice = false)

        assertEquals(8 * PlaybackMemoryBudget.MIB, budget.targetBufferBytes)
        assertEquals(30_000, budget.backBufferMs)
        assertEquals(16L * PlaybackMemoryBudget.MIB, budget.pairTargetBufferBytes)
    }

    @Test
    fun tightHeapDevicesReduceBothPlayersWithoutDisablingCrossfade() {
        val budget = PlaybackMemoryBudget.forDevice(memoryClassMb = 256, lowRamDevice = false)

        assertEquals(6 * PlaybackMemoryBudget.MIB, budget.targetBufferBytes)
        assertEquals(10_000, budget.backBufferMs)
        assertTrue(budget.pairTargetBufferBytes < 16L * PlaybackMemoryBudget.MIB)
    }

    @Test
    fun lowRamDevicesUseTheSmallestBufferBudget() {
        val budget = PlaybackMemoryBudget.forDevice(memoryClassMb = 512, lowRamDevice = true)

        assertEquals(5 * PlaybackMemoryBudget.MIB, budget.targetBufferBytes)
        assertEquals(5_000, budget.backBufferMs)
        assertEquals(10L * PlaybackMemoryBudget.MIB, budget.pairTargetBufferBytes)
    }

    @Test
    fun tinyAndInvalidMemoryClassesAreHandledAsConstrained() {
        val tiny = PlaybackMemoryBudget.forDevice(memoryClassMb = 64, lowRamDevice = false)
        val invalid = PlaybackMemoryBudget.forDevice(memoryClassMb = 0, lowRamDevice = false)

        assertEquals(5 * PlaybackMemoryBudget.MIB, tiny.targetBufferBytes)
        assertEquals(tiny, invalid)
    }

    @Test
    fun theStandbyAndActivePlayersKeepTheSameSymmetricBudget() {
        val budget = PlaybackMemoryBudget.forDevice(memoryClassMb = 192, lowRamDevice = false)

        assertEquals(
            budget.targetBufferBytes.toLong() * PlaybackMemoryBudget.PLAYER_COUNT,
            budget.pairTargetBufferBytes,
        )
    }
}
