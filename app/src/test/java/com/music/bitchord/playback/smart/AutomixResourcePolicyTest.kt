package com.music.bitchord.playback.smart

import com.music.bitchord.data.settings.AutomixPerformanceMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AutomixResourcePolicyTest {
    @Test fun explicitProfilesAreNotChangedByDevicePressure() {
        val pressure = AutomixResourceSnapshot(isInBackground=true,powerSave=true,thermalStatus=3,batteryPercent=5)
        assertEquals(AutomixPerformanceMode.EFFICIENT,AutomixResourcePolicy.choose(AutomixPerformanceMode.EFFICIENT,pressure))
        assertEquals(AutomixPerformanceMode.BALANCED,AutomixResourcePolicy.choose(AutomixPerformanceMode.BALANCED,pressure))
        assertEquals(AutomixPerformanceMode.PERFORMANCE,AutomixResourcePolicy.choose(AutomixPerformanceMode.PERFORMANCE,pressure))
    }
    @Test fun automaticUsesEfficientBudgetUnderHeavyPressure() {
        assertEquals(AutomixPerformanceMode.EFFICIENT,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(isInBackground=true,memoryClassMb=512)))
        assertEquals(AutomixPerformanceMode.EFFICIENT,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(thermalStatus=2,memoryClassMb=512)))
        assertEquals(AutomixPerformanceMode.EFFICIENT,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(powerSave=true,memoryClassMb=512)))
    }
    @Test fun automaticBalancesWarmOrBatteryLimitedDevices() {
        assertEquals(AutomixPerformanceMode.BALANCED,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(thermalStatus=1,memoryClassMb=512)))
        assertEquals(AutomixPerformanceMode.BALANCED,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(batteryPercent=30,isCharging=false,memoryClassMb=512)))
    }
    @Test fun automaticUsesFullBudgetOnlyWhenCoolAndCharging() {
        assertEquals(AutomixPerformanceMode.PERFORMANCE,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(batteryPercent=90,isCharging=true,memoryClassMb=512)))
        assertEquals(AutomixPerformanceMode.BALANCED,AutomixResourcePolicy.choose(
            AutomixPerformanceMode.AUTOMATIC,AutomixResourceSnapshot(batteryPercent=90,isCharging=false,memoryClassMb=512)))
    }

    @Test
    fun lowRamDevicesKeepTheSmallestInMemoryAnalysisCache() {
        assertEquals(8, AutomixResourcePolicy.resultCacheEntries(isLowRamDevice = true, memoryClassMb = 512))
        assertEquals(8, AutomixResourcePolicy.resultCacheEntries(isLowRamDevice = false, memoryClassMb = 192))
    }

    @Test
    fun cacheCapacityScalesWithTheAppMemoryClass() {
        assertEquals(16, AutomixResourcePolicy.resultCacheEntries(isLowRamDevice = false, memoryClassMb = 256))
        assertEquals(24, AutomixResourcePolicy.resultCacheEntries(isLowRamDevice = false, memoryClassMb = 384))
        assertEquals(32, AutomixResourcePolicy.resultCacheEntries(isLowRamDevice = false, memoryClassMb = 512))
    }

}